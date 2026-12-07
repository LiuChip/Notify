"""Undo a confirmed organizer transaction using persisted inverse snapshots."""

from contextlib import closing
import hashlib
import hmac
import json
from pathlib import Path
import sqlite3
import sys

if __package__:
    from .organize_apply_operations import split_membership
    from .organize_refresh_event import refresh_event
    from .organize_reminder_outbox import record_reminder_recovery
else:
    from organize_apply_operations import split_membership
    from organize_refresh_event import refresh_event
    from organize_reminder_outbox import record_reminder_recovery

_EVENT = "SELECT * FROM event WHERE id=?"
_EVENT_COLUMNS = ('title', 'category', 'status', 'start_at', 'end_at', 'merged_from', 'created_at', 'updated_at')
_RESTORE_EVENT = """UPDATE event SET title=?,category=?,status=?,start_at=?,end_at=?,merged_from=?,
                    created_at=?,updated_at=? WHERE id=?"""


_ITEM = "SELECT * FROM item WHERE id=?"
_ITEM_COLUMNS = (
    'event_id', 'type', 'title', 'due', 'due_inferred', 'due_raw', 'next_occurrence', 'rrule', 'done',
    'content', 'source_items', 'merged_into', 'deleted_at', 'source_app', 'source_sender',
    'importance', 'ai_created', 'created_at', 'updated_at',
)
_RESTORE_ITEM = """UPDATE item SET event_id=?,type=?,title=?,due=?,due_inferred=?,due_raw=?,next_occurrence=?,
                   rrule=?,done=?,content=?,source_items=?,merged_into=?,deleted_at=?,source_app=?,
                   source_sender=?,importance=?,ai_created=?,created_at=?,updated_at=? WHERE id=?"""


class _Stale(ValueError):
    """The stored undo contract no longer matches the schedule."""


def _require(condition):
    if not condition:
        raise _Stale


def _id(value):
    _require(type(value) is int and 0 < value < 2**63)
    return value


def _snapshot(value, row_id, columns):
    _require(isinstance(value, dict) and value.keys() == {'id', *columns})
    _require(_id(value['id']) == row_id)
    _require(all(v is None or type(v) in (str, int, float) for v in value.values()))
    return value


def _row(connection, query, row_id):
    cursor = connection.execute(query, (row_id,))
    row = cursor.fetchone()
    return None if row is None else dict(zip((column[0] for column in cursor.description), row))


def _ids(values):
    _require(isinstance(values, list))
    return [_id(value) for value in values]


def _children(connection, event_id):
    return {row[0] for row in connection.execute('SELECT id FROM item WHERE event_id=?', (event_id,))}


def _restore(connection, sql, columns, snapshot):
    _require(connection.execute(sql, tuple(snapshot[key] for key in (*columns, 'id'))).rowcount == 1)


def _plan_item_restores(inverse, ids, final_items, actions, affected):
    before, after = inverse['beforeItems'], inverse['afterItems']
    _require(isinstance(before, list) and isinstance(after, list) and len(ids) == len(before) == len(after))
    for item_id, previous, current in zip(ids, before, after):
        actions.append((_RESTORE_ITEM, _snapshot(previous, item_id, _ITEM_COLUMNS)))
        final_items[item_id] = _snapshot(current, item_id, _ITEM_COLUMNS)
    affected.update(ids)


def _reverse(connection, operations, now):
    affected = set()
    _require(all(isinstance(operation, dict) and isinstance(inverse, dict) for operation, inverse in operations))
    event_undo = operations[0][1].get('eventUndo', {})
    _require(isinstance(event_undo, dict))
    for key, snapshot in event_undo.items():
        event_id = _id(int(key))
        _require(key == str(event_id))
        after = _snapshot(snapshot['after'], event_id, _EVENT_COLUMNS)
        _snapshot(snapshot['before'], event_id, _EVENT_COLUMNS)
        _require(_row(connection, _EVENT, event_id) == after)
        _require(_children(connection, event_id) == set(_ids(snapshot['afterChildren'])))
        _ids(snapshot['beforeChildren'])
        affected.update(row[0] for row in connection.execute(
            "SELECT id FROM item WHERE event_id=? AND type='task'", (event_id,)))

    # Both producers keep transaction-wide snapshots for Attach, SoftDelete and
    # MergeItem sources. Walking forward selects the final snapshot for each item.
    actions = []
    final_items = {}
    created_events = set()
    covered_events = {int(key) for key in event_undo}
    referenced_events = set()
    for operation, inverse in operations:
        kind = operation['kind']
        if kind in ('CreateEvent', 'MergeEvent', 'RenameEvent'):
            created = kind != 'RenameEvent'
            event_id = _id(inverse['createdEventId'] if created else operation['eventId'])
            referenced_events.add(event_id)
            snapshot = event_undo[str(event_id)]
            _require(inverse['afterEvent'] == snapshot['after'])
            _require(set(_ids(inverse['afterChildren'])) == set(_ids(snapshot['afterChildren'])))
            if created:
                _require(event_id not in created_events)
                created_events.add(event_id)
                actions.append(('DELETE FROM event WHERE id=?', event_id))
                if kind == 'MergeEvent':
                    sources = set(_ids(operation['sourceIds']))
                    _require(len(sources) >= 2 and event_id not in sources)
                    referenced_events.update(sources)
                    before = inverse['beforeItems']
                    _require(isinstance(before, list))
                    ids = [_id(row['id']) for row in before]
                    _require(len(ids) == len(set(ids)) and all(row['event_id'] in sources for row in before))
                    _plan_item_restores(inverse, ids, final_items, actions, affected)
                    _require(all(final_items[item_id]['event_id'] == event_id for item_id in ids))
            else:
                _require(inverse['beforeEvent'] == snapshot['before'])
        elif kind in ('CreateItem', 'MergeItem'):
            item_id = _id(inverse['createdItemId'])
            final_items[item_id] = _snapshot(inverse['afterItem'], item_id, _ITEM_COLUMNS)
            affected.add(item_id)
            actions.append(('DELETE FROM item WHERE id=?', item_id))
            if kind == 'MergeItem':
                ids = list(dict.fromkeys(_ids(operation['sourceIds'])))
                _require(ids and item_id not in ids)
                _plan_item_restores(inverse, ids, final_items, actions, affected)
        elif kind in ('Attach', 'SoftDelete'):
            item_id = _id(operation['itemId'])
            before = _snapshot(inverse['beforeItem'], item_id, _ITEM_COLUMNS)
            final_items[item_id] = _snapshot(inverse['afterItem'], item_id, _ITEM_COLUMNS)
            affected.add(item_id)
            actions.append((_RESTORE_ITEM, before))
            if kind == 'Attach' and inverse['afterEventId'] is not None:
                referenced_events.add(_id(inverse['afterEventId']))
        elif kind == 'SplitEvent':
            event_id = _id(operation['eventId'])
            sources, destinations = split_membership(event_undo[str(event_id)]['before'])
            referenced_events.update(sources | {event_id})
            _plan_item_restores(inverse, list(destinations), final_items, actions, affected)
            before = inverse['beforeItems']
            _require(all(row['event_id'] == event_id for row in before))
            _require(all(final_items[item_id]['event_id'] == target for item_id, target in destinations.items()))
        else:
            raise _Stale
    item_snapshots = [value for sql, value in actions if sql == _RESTORE_ITEM]
    referenced_events.update(_id(row['event_id']) for row in (*item_snapshots, *final_items.values())
                             if row['event_id'] is not None)
    _require(referenced_events == covered_events)
    for item_id, snapshot in final_items.items():
        _require(_row(connection, _ITEM, item_id) == snapshot)
    for sql, value in reversed(actions):
        if sql == _RESTORE_ITEM:
            _restore(connection, sql, _ITEM_COLUMNS, value)
        else:
            if sql == 'DELETE FROM event WHERE id=?':
                _require(not _children(connection, value))
            _require(connection.execute(sql, (value,)).rowcount == 1)

    for key, snapshot in event_undo.items():
        event_id = int(key)
        expected = set(_ids(snapshot['beforeChildren']))
        if event_id in created_events:
            _require(not expected)
        else:
            _require(_children(connection, event_id) == expected)
            _restore(connection, _RESTORE_EVENT, _EVENT_COLUMNS, snapshot['before'])
            # Unchanged membership can still contain children edited since apply.
            refresh_event(connection, event_id, now)
    return affected


def undo_applied(connection: sqlite3.Connection, transaction_id: str, token: str, now: str) -> set[int] | None:
    """Return affected item IDs after commit, or None for a stale authorization or inverse.

    The caller owns an idle connection. SQLite errors propagate after rollback.
    """
    if connection.in_transaction:
        raise ValueError('Organizer undo requires an idle connection')
    connection.execute('BEGIN IMMEDIATE')
    try:
        stored = connection.execute(
            "SELECT undo_token_hash FROM change_transaction WHERE id=? AND kind='organizer' AND status='applied'",
            (transaction_id,),
        ).fetchone()
        digest = hashlib.sha256(token.encode('utf-8')).hexdigest()
        _require(stored and isinstance(stored[0], str) and stored[0].isascii() and hmac.compare_digest(stored[0], digest))
        rows = connection.execute(
            'SELECT seq,forward_args,inverse_args FROM change_operation WHERE transaction_id=? ORDER BY seq',
            (transaction_id,),
        ).fetchall()
        _require(rows and all(seq == expected for expected, (seq, _, _) in enumerate(rows, 1)))
        try:
            operations = [(json.loads(forward), json.loads(inverse)) for _, forward, inverse in rows]
            affected = _reverse(connection, operations, now)
        except (ValueError, KeyError, TypeError, RecursionError):
            return None
        record_reminder_recovery(connection, affected, now)
        _require(connection.execute(
            "UPDATE change_transaction SET status='rolled_back',rolled_back_at=?,undo_token_hash=NULL "
            "WHERE id=? AND kind='organizer' AND status='applied' AND undo_token_hash=?",
            (now, transaction_id, digest),
        ).rowcount == 1)
        connection.commit()
        return affected
    except _Stale:
        return None
    finally:
        if connection.in_transaction:
            connection.rollback()


def main(argv):
    if len(argv) != 3:
        raise ValueError('Expected database and app-owned request paths')
    database, request = map(Path, argv[1:])
    data = json.loads(request.read_text(encoding='utf-8'))
    with closing(sqlite3.connect(database.absolute().as_uri() + '?mode=rw', uri=True, timeout=1.0)) as connection:
        connection.execute('PRAGMA foreign_keys=ON')
        affected = undo_applied(connection, **data)
    print(json.dumps({'item_ids': sorted(affected) if affected is not None else None}, separators=(',', ':')))


if __name__ == '__main__':
    try:
        main(sys.argv)
    except (OSError, sqlite3.Error, ValueError, TypeError, KeyError) as exc:
        print('organize_undo failed: ' + type(exc).__name__, file=sys.stderr)
        sys.exit(2)
