package com.example.qqaihelper.data

import android.content.Context
import android.database.sqlite.SQLiteDatabase
import android.database.sqlite.SQLiteOpenHelper

class ScheduleDbHelper(
    context: Context,
    databaseName: String = DATABASE_NAME
) : SQLiteOpenHelper(context, databaseName, null, DATABASE_VERSION) {

    override fun onConfigure(db: SQLiteDatabase) {
        super.onConfigure(db)
        db.setForeignKeyConstraintsEnabled(true)
        db.enableWriteAheadLogging()
    }

    override fun onCreate(db: SQLiteDatabase) = createSchema(db, DATABASE_VERSION)

    override fun onOpen(db: SQLiteDatabase) {
        super.onOpen(db)
        // Keep the local change counter out of the portable schema and old backup files.
        if (!db.isReadOnly) ScheduleRevision.install(db)
    }

    internal fun createSchema(db: SQLiteDatabase, version: Int) {
        val hasCoreSchema = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='item'", null).use { it.moveToFirst() }
        if (!hasCoreSchema) createCoreTables(db)
        require(version in 2..DATABASE_VERSION)
        createSupportTables(db, version)
        if (version >= 4) db.execSQL("CREATE UNIQUE INDEX tool_one_normal_per_name ON tool(name) WHERE status='normal'")
        createIndexesAndViews(db)
    }

    private fun createCoreTables(db: SQLiteDatabase) {
        db.execSQL(
            """
            CREATE TABLE event (
              id           INTEGER PRIMARY KEY AUTOINCREMENT,
              title        TEXT NOT NULL,
              category     TEXT,
              status       TEXT DEFAULT 'active',
              start_at     TEXT,
              end_at       TEXT,
              merged_from  TEXT,
              created_at   TEXT NOT NULL,
              updated_at   TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE item (
              id              INTEGER PRIMARY KEY AUTOINCREMENT,
              event_id        INTEGER REFERENCES event(id) ON DELETE SET NULL,
              type            TEXT NOT NULL CHECK(type IN ('schedule','task','memo')),
              title           TEXT NOT NULL,
              due             TEXT NOT NULL,
              due_at          TEXT,
              due_inferred    INTEGER DEFAULT 0,
              due_raw         TEXT,
              next_occurrence TEXT,
              rrule           TEXT,
              done            INTEGER DEFAULT 0,
              content         TEXT,
              source_items    TEXT,
              merged_into     INTEGER,
              parent_id       INTEGER REFERENCES item(id) ON DELETE SET NULL,
              sort_order      INTEGER NOT NULL DEFAULT 0,
              deleted_at      TEXT,
              source_app      TEXT,
              source_sender   TEXT,
              importance      TEXT,
              ai_created      INTEGER DEFAULT 0,
              created_at      TEXT NOT NULL,
              updated_at      TEXT
            )
            """.trimIndent()
        )
    }

    private fun createSupportTables(db: SQLiteDatabase, version: Int) {
        db.execSQL(
            """
            CREATE TABLE draft (
              id            INTEGER PRIMARY KEY AUTOINCREMENT,
              source        TEXT NOT NULL,
              raw_content   TEXT NOT NULL,
              proposed_json TEXT NOT NULL,
              reason        TEXT NOT NULL,
              status        TEXT NOT NULL DEFAULT 'pending',
              created_at    TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE profile (
              id         INTEGER PRIMARY KEY AUTOINCREMENT,
              fact       TEXT NOT NULL,
              category   TEXT NOT NULL DEFAULT 'general',
              profile_key TEXT,
              description TEXT,
              confidence REAL NOT NULL DEFAULT 1.0,
              source     TEXT,
              last_used  TEXT,
              use_count  INTEGER NOT NULL DEFAULT 0,
              expires_at TEXT,
              status     TEXT NOT NULL DEFAULT 'active',
              created_at TEXT NOT NULL,
              updated_at TEXT NOT NULL DEFAULT ''
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE capture_rule (
              package_name    TEXT PRIMARY KEY,
              enabled         INTEGER NOT NULL DEFAULT 1,
              keywords_json   TEXT NOT NULL DEFAULT '[]',
              keyword_mode    TEXT NOT NULL DEFAULT 'any',
              generic_enabled INTEGER NOT NULL DEFAULT 0,
              generic_prompt  TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE tool (
              id              INTEGER PRIMARY KEY AUTOINCREMENT,
              name            TEXT NOT NULL${if (version < 4) " UNIQUE" else ""},
              extensions_json TEXT NOT NULL DEFAULT '[]',
              description     TEXT NOT NULL,
              script_path     TEXT NOT NULL,
              status          TEXT NOT NULL DEFAULT 'pending',
              last_used       TEXT,
              use_count       INTEGER NOT NULL DEFAULT 0,
              success_count   INTEGER NOT NULL DEFAULT 0,
              failure_count   INTEGER NOT NULL DEFAULT 0,
              sample_path     TEXT,
              expected_sha256 TEXT,
              builtin         INTEGER NOT NULL DEFAULT 0${if (version >= 4) ",\n              predecessor_id INTEGER REFERENCES tool(id) ON DELETE SET NULL,\n              approved_at TEXT,\n              approved_by TEXT" else ""}${if (version >= 5) ",\n              recovery_reason TEXT" else ""}
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE change_transaction (
              id         TEXT PRIMARY KEY,
              status     TEXT NOT NULL DEFAULT 'proposed',
              created_at TEXT NOT NULL,
              applied_at TEXT,
              rolled_back_at TEXT${if (version >= 3) ",\n              kind TEXT NOT NULL DEFAULT 'legacy',\n              undo_token_hash TEXT,\n              lifecycle_id TEXT" else ""}
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE audit_log (
              id             INTEGER PRIMARY KEY AUTOINCREMENT,
              action         TEXT NOT NULL,
              item_id        INTEGER REFERENCES item(id) ON DELETE SET NULL,
              transaction_id TEXT REFERENCES change_transaction(id) ON DELETE SET NULL,
              reason         TEXT,
              created_at     TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX idx_audit_transaction ON audit_log(transaction_id, id)")
        db.execSQL("CREATE INDEX idx_item_created ON item(created_at, id)")
        db.execSQL(
            """
            CREATE TABLE change_operation (
              id             INTEGER PRIMARY KEY AUTOINCREMENT,
              transaction_id TEXT NOT NULL REFERENCES change_transaction(id) ON DELETE CASCADE,
              seq            INTEGER NOT NULL,
              forward_sql    TEXT NOT NULL,
              inverse_sql    TEXT NOT NULL,
              forward_args   TEXT,
              inverse_args   TEXT,
              UNIQUE(transaction_id, seq)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE rule_stat (
              package_name   TEXT NOT NULL REFERENCES capture_rule(package_name) ON DELETE CASCADE,
              day            TEXT NOT NULL,
              captured       INTEGER NOT NULL DEFAULT 0,
              keyword_hit    INTEGER NOT NULL DEFAULT 0,
              generic_judged INTEGER NOT NULL DEFAULT 0,
              generic_kept   INTEGER NOT NULL DEFAULT 0,
              PRIMARY KEY (package_name, day)
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE reminder (
              id           INTEGER PRIMARY KEY AUTOINCREMENT,
              item_id      INTEGER NOT NULL REFERENCES item(id) ON DELETE CASCADE,
              trigger_at   TEXT NOT NULL,
              request_code INTEGER NOT NULL UNIQUE,
              status       TEXT NOT NULL DEFAULT 'scheduled',
              label        TEXT,
              explicit     INTEGER NOT NULL DEFAULT 0,
              recurrence_rule TEXT,
              local_time   TEXT
            )
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE TABLE notification_processing (
              id              TEXT PRIMARY KEY,
              source_app      TEXT,
              source_sender   TEXT,
              raw_content     TEXT NOT NULL,
              document_uri    TEXT,
              status          TEXT NOT NULL,
              attempt         INTEGER NOT NULL DEFAULT 0,
              item_ids_json   TEXT NOT NULL DEFAULT '[]',
              draft_id        INTEGER,
              error_kind      TEXT,
              ${if (version >= 14) "candidate_count INTEGER NOT NULL DEFAULT 1," else ""}
              created_at      TEXT NOT NULL,
              updated_at      TEXT NOT NULL
            )
            """.trimIndent()
        )
        db.execSQL("CREATE INDEX notification_processing_status ON notification_processing(status, updated_at)")
        db.execSQL("CREATE INDEX reminder_item_status ON reminder(item_id, status, trigger_at)")
        db.execSQL("CREATE INDEX profile_category_key ON profile(category, profile_key)")
        db.execSQL("""CREATE TABLE item_change_history (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              item_id INTEGER REFERENCES item(id) ON DELETE SET NULL,
              action TEXT NOT NULL,
              before_json TEXT,
              after_json TEXT,
              source TEXT,
              actor TEXT,
              created_at TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX item_change_history_item ON item_change_history(item_id, created_at)")
        db.execSQL(
            """CREATE TABLE model_usage (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              model TEXT NOT NULL,
              purpose TEXT NOT NULL,
              provider TEXT NOT NULL,
              success INTEGER NOT NULL,
              prompt_tokens INTEGER,
              completion_tokens INTEGER,
              total_tokens INTEGER,
              created_at TEXT NOT NULL
            )"""
        )
        db.execSQL("CREATE INDEX model_usage_filter ON model_usage(created_at, model, purpose)")
        db.execSQL("""CREATE TABLE agent_run (
              id TEXT PRIMARY KEY, session_id TEXT, message_id INTEGER, status TEXT NOT NULL, checkpoint TEXT,
              error_kind TEXT, created_at TEXT NOT NULL, updated_at TEXT NOT NULL)""")
        db.execSQL("CREATE TABLE agent_side_effect (idempotency_key TEXT PRIMARY KEY, run_id TEXT NOT NULL, committed_at TEXT NOT NULL)")
        db.execSQL("CREATE TABLE agent_transcript (id INTEGER PRIMARY KEY AUTOINCREMENT, run_id TEXT NOT NULL REFERENCES agent_run(id) ON DELETE CASCADE, sequence INTEGER NOT NULL, kind TEXT NOT NULL, summary TEXT NOT NULL, payload_json TEXT, created_at TEXT NOT NULL, UNIQUE(run_id, sequence))")
        db.execSQL("CREATE INDEX agent_transcript_run ON agent_transcript(run_id, sequence)")
        db.execSQL("CREATE INDEX idx_item_parent ON item(parent_id, sort_order)")
    }

    override fun onUpgrade(db: SQLiteDatabase, oldVersion: Int, newVersion: Int) {
        require(oldVersion in 1 until DATABASE_VERSION && newVersion == DATABASE_VERSION) {
            "Unsupported schedule database upgrade: $oldVersion -> $newVersion"
        }
        if (oldVersion < 3) upgradeOrganizerMetadata(db)
        if (oldVersion < 4) {
            val toolExists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='tool'", null).use { it.moveToFirst() }
            if (toolExists) upgradeToolsToV4(db)
            else {
                db.execSQL("CREATE TABLE tool (id INTEGER PRIMARY KEY AUTOINCREMENT, name TEXT NOT NULL, extensions_json TEXT NOT NULL DEFAULT '[]', description TEXT NOT NULL, script_path TEXT NOT NULL, status TEXT NOT NULL DEFAULT 'pending', last_used TEXT, use_count INTEGER NOT NULL DEFAULT 0, success_count INTEGER NOT NULL DEFAULT 0, failure_count INTEGER NOT NULL DEFAULT 0, sample_path TEXT, expected_sha256 TEXT, builtin INTEGER NOT NULL DEFAULT 0, predecessor_id INTEGER REFERENCES tool(id) ON DELETE SET NULL, approved_at TEXT, approved_by TEXT)")
                db.execSQL("CREATE UNIQUE INDEX tool_one_normal_per_name ON tool(name) WHERE status='normal'")
            }
        }
        if (oldVersion < 5) db.execSQL("ALTER TABLE tool ADD COLUMN recovery_reason TEXT")
        if (oldVersion < 7) upgradeDomainDeadline(db)
        if (oldVersion < 8) upgradeNotifyContracts(db)
        if (oldVersion < 9) upgradeReminderRecurrence(db)
        upgradeProfileMetadata(db)
        upgradeDurableFeatureStores(db)
        if (oldVersion in 2..5) EventArchiveRefresher.reviveOverdueTasks(db, System.currentTimeMillis())
    }

    /** Adds tables introduced after database version 9 without rebuilding user-owned rows. */
    private fun upgradeDurableFeatureStores(db: SQLiteDatabase) {
        db.execSQL("""CREATE TABLE IF NOT EXISTS notification_processing (
              id TEXT PRIMARY KEY, source_app TEXT, source_sender TEXT, raw_content TEXT NOT NULL,
              document_uri TEXT, status TEXT NOT NULL, attempt INTEGER NOT NULL DEFAULT 0,
              item_ids_json TEXT NOT NULL DEFAULT '[]', draft_id INTEGER, error_kind TEXT,
              candidate_count INTEGER NOT NULL DEFAULT 1,
              created_at TEXT NOT NULL, updated_at TEXT NOT NULL)""")
        val notificationColumns = tableColumns(db, "notification_processing")
        if ("draft_id" !in notificationColumns) db.execSQL("ALTER TABLE notification_processing ADD COLUMN draft_id INTEGER")
        if ("candidate_count" !in notificationColumns) {
            db.execSQL("ALTER TABLE notification_processing ADD COLUMN candidate_count INTEGER NOT NULL DEFAULT 1")
        }
        db.execSQL("CREATE INDEX IF NOT EXISTS notification_processing_status ON notification_processing(status, updated_at)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS model_usage (
              id INTEGER PRIMARY KEY AUTOINCREMENT, model TEXT NOT NULL, purpose TEXT NOT NULL,
              provider TEXT NOT NULL, success INTEGER NOT NULL, prompt_tokens INTEGER,
              completion_tokens INTEGER, total_tokens INTEGER, created_at TEXT NOT NULL)""")
        db.execSQL("CREATE INDEX IF NOT EXISTS model_usage_filter ON model_usage(created_at, model, purpose)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS agent_run (
              id TEXT PRIMARY KEY, session_id TEXT, message_id INTEGER, status TEXT NOT NULL, checkpoint TEXT,
              error_kind TEXT, created_at TEXT NOT NULL, updated_at TEXT NOT NULL)""")
        val runColumns = tableColumns(db, "agent_run")
        if ("message_id" !in runColumns) db.execSQL("ALTER TABLE agent_run ADD COLUMN message_id INTEGER")
        db.execSQL("CREATE TABLE IF NOT EXISTS agent_side_effect (idempotency_key TEXT PRIMARY KEY, run_id TEXT NOT NULL, committed_at TEXT NOT NULL)")
        db.execSQL("""CREATE TABLE IF NOT EXISTS agent_transcript (
              id INTEGER PRIMARY KEY AUTOINCREMENT, run_id TEXT NOT NULL REFERENCES agent_run(id) ON DELETE CASCADE,
              sequence INTEGER NOT NULL, kind TEXT NOT NULL, summary TEXT NOT NULL, payload_json TEXT,
              created_at TEXT NOT NULL, UNIQUE(run_id, sequence))""")
        db.execSQL("CREATE INDEX IF NOT EXISTS agent_transcript_run ON agent_transcript(run_id, sequence)")
    }

    private fun upgradeReminderRecurrence(db: SQLiteDatabase) {
        val columns = tableColumns(db, "reminder")
        if ("recurrence_rule" !in columns) db.execSQL("ALTER TABLE reminder ADD COLUMN recurrence_rule TEXT")
        if ("local_time" !in columns) db.execSQL("ALTER TABLE reminder ADD COLUMN local_time TEXT")
    }

    /** Adds the nullable domain deadline while retaining the legacy due anchor for old callers. */
    private fun upgradeDomainDeadline(db: SQLiteDatabase) {
        val columns = db.rawQuery("PRAGMA table_info(item)", null).use { cursor ->
            buildSet {
                val index = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) add(cursor.getString(index))
            }
        }
        if ("due_at" !in columns) db.execSQL("ALTER TABLE item ADD COLUMN due_at TEXT")
        val hasType = columns.contains("type") && columns.contains("due_inferred") && columns.contains("due")
        if (hasType) {
            db.execSQL("UPDATE item SET due_at = CASE WHEN type = 'task' AND due_inferred = 1 THEN NULL ELSE due END WHERE due_at IS NULL AND due IS NOT NULL")
        } else if (columns.contains("due")) {
            db.execSQL("UPDATE item SET due_at = due WHERE due_at IS NULL AND due IS NOT NULL")
        }
    }

    private fun upgradeNotifyContracts(db: SQLiteDatabase) {
        val itemColumns = tableColumns(db, "item")
        if ("parent_id" !in itemColumns) db.execSQL("ALTER TABLE item ADD COLUMN parent_id INTEGER REFERENCES item(id) ON DELETE SET NULL")
        if ("sort_order" !in itemColumns) db.execSQL("ALTER TABLE item ADD COLUMN sort_order INTEGER NOT NULL DEFAULT 0")
        val profileExists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='profile'", null).use { it.moveToFirst() }
        if (!profileExists) {
            db.execSQL("CREATE TABLE profile (id INTEGER PRIMARY KEY AUTOINCREMENT, fact TEXT NOT NULL, category TEXT NOT NULL DEFAULT 'general', profile_key TEXT, description TEXT, confidence REAL NOT NULL DEFAULT 1.0, source TEXT, last_used TEXT, use_count INTEGER NOT NULL DEFAULT 0, expires_at TEXT, status TEXT NOT NULL DEFAULT 'active', created_at TEXT NOT NULL)")
        }
        val profileColumns = tableColumns(db, "profile")
        if ("category" !in profileColumns) db.execSQL("ALTER TABLE profile ADD COLUMN category TEXT NOT NULL DEFAULT 'general'")
        if ("profile_key" !in profileColumns) db.execSQL("ALTER TABLE profile ADD COLUMN profile_key TEXT")
        if ("description" !in profileColumns) db.execSQL("ALTER TABLE profile ADD COLUMN description TEXT")
        val reminderExists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='reminder'", null).use { it.moveToFirst() }
        val reminderColumns = if (reminderExists) tableColumns(db, "reminder") else emptySet()
        if (!reminderExists || "id" !in reminderColumns || "label" !in reminderColumns) {
            if (!reminderExists) {
                db.execSQL("CREATE TABLE reminder (id INTEGER PRIMARY KEY AUTOINCREMENT, item_id INTEGER NOT NULL REFERENCES item(id) ON DELETE CASCADE, trigger_at TEXT NOT NULL, request_code INTEGER NOT NULL UNIQUE, status TEXT NOT NULL DEFAULT 'scheduled', label TEXT, explicit INTEGER NOT NULL DEFAULT 0)")
            } else {
            db.execSQL("ALTER TABLE reminder RENAME TO reminder_legacy")
            db.execSQL("CREATE TABLE reminder (id INTEGER PRIMARY KEY AUTOINCREMENT, item_id INTEGER NOT NULL REFERENCES item(id) ON DELETE CASCADE, trigger_at TEXT NOT NULL, request_code INTEGER NOT NULL UNIQUE, status TEXT NOT NULL DEFAULT 'scheduled', label TEXT, explicit INTEGER NOT NULL DEFAULT 0)")
            db.execSQL("INSERT OR IGNORE INTO reminder(item_id,trigger_at,request_code,status) SELECT item_id,trigger_at,request_code,status FROM reminder_legacy")
            db.execSQL("DROP TABLE reminder_legacy")
            }
        }
        if ("explicit" !in tableColumns(db, "reminder")) db.execSQL("ALTER TABLE reminder ADD COLUMN explicit INTEGER NOT NULL DEFAULT 0")
        db.execSQL("CREATE INDEX IF NOT EXISTS reminder_item_status ON reminder(item_id, status, trigger_at)")
        db.execSQL("CREATE TABLE IF NOT EXISTS item_change_history (id INTEGER PRIMARY KEY AUTOINCREMENT, item_id INTEGER REFERENCES item(id) ON DELETE SET NULL, action TEXT NOT NULL, before_json TEXT, after_json TEXT, source TEXT, actor TEXT, created_at TEXT NOT NULL)")
        db.execSQL("CREATE INDEX IF NOT EXISTS item_change_history_item ON item_change_history(item_id, created_at)")
        db.execSQL("CREATE INDEX IF NOT EXISTS profile_category_key ON profile(category, profile_key)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_item_parent ON item(parent_id, sort_order)")
    }

    /** Adds profile edit metadata without changing user-confirmed facts or their timestamps. */
    private fun upgradeProfileMetadata(db: SQLiteDatabase) {
        val profileExists = db.rawQuery("SELECT 1 FROM sqlite_master WHERE type='table' AND name='profile'", null).use { it.moveToFirst() }
        if (!profileExists) {
            db.execSQL("CREATE TABLE profile (id INTEGER PRIMARY KEY AUTOINCREMENT, fact TEXT NOT NULL, category TEXT NOT NULL DEFAULT 'general', profile_key TEXT, description TEXT, confidence REAL NOT NULL DEFAULT 1.0, source TEXT, last_used TEXT, use_count INTEGER NOT NULL DEFAULT 0, expires_at TEXT, status TEXT NOT NULL DEFAULT 'active', created_at TEXT NOT NULL, updated_at TEXT NOT NULL DEFAULT '')")
            return
        }
        val columns = tableColumns(db, "profile")
        if ("category" !in columns) db.execSQL("ALTER TABLE profile ADD COLUMN category TEXT NOT NULL DEFAULT 'general'")
        if ("profile_key" !in columns) db.execSQL("ALTER TABLE profile ADD COLUMN profile_key TEXT")
        if ("description" !in columns) db.execSQL("ALTER TABLE profile ADD COLUMN description TEXT")
        if ("updated_at" !in columns) {
            db.execSQL("ALTER TABLE profile ADD COLUMN updated_at TEXT NOT NULL DEFAULT ''")
        }
        db.execSQL("UPDATE profile SET updated_at=created_at WHERE updated_at IS NULL OR updated_at=''")
        db.execSQL("CREATE INDEX IF NOT EXISTS profile_category_key ON profile(category, profile_key)")
    }

    private fun tableColumns(db: SQLiteDatabase, table: String): Set<String> =
        db.rawQuery("PRAGMA table_info($table)", null).use { cursor ->
            buildSet { while (cursor.moveToNext()) add(cursor.getString(cursor.getColumnIndexOrThrow("name"))) }
        }

    private fun upgradeOrganizerMetadata(db: SQLiteDatabase) {
        db.execSQL("CREATE TABLE IF NOT EXISTS change_transaction (id TEXT PRIMARY KEY, status TEXT NOT NULL DEFAULT 'proposed', created_at TEXT NOT NULL, applied_at TEXT, rolled_back_at TEXT, kind TEXT NOT NULL DEFAULT 'legacy', undo_token_hash TEXT, lifecycle_id TEXT)")
        val transactionColumns = changeTransactionColumns(db)
        if ("rolled_back_at" !in transactionColumns) db.execSQL("ALTER TABLE change_transaction ADD COLUMN rolled_back_at TEXT")
        if ("kind" !in transactionColumns) db.execSQL("ALTER TABLE change_transaction ADD COLUMN kind TEXT NOT NULL DEFAULT 'legacy'")
        if ("undo_token_hash" !in transactionColumns) db.execSQL("ALTER TABLE change_transaction ADD COLUMN undo_token_hash TEXT")
        if ("lifecycle_id" !in transactionColumns) db.execSQL("ALTER TABLE change_transaction ADD COLUMN lifecycle_id TEXT")
        db.execSQL("UPDATE change_transaction SET kind='legacy' WHERE kind IS NULL OR kind=''")
        db.execSQL("CREATE TABLE IF NOT EXISTS capture_rule (package_name TEXT PRIMARY KEY, enabled INTEGER NOT NULL DEFAULT 1, keywords_json TEXT NOT NULL DEFAULT '[]', keyword_mode TEXT NOT NULL DEFAULT 'any', generic_enabled INTEGER NOT NULL DEFAULT 0, generic_prompt TEXT)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_audit_transaction ON audit_log(transaction_id, id)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_item_created ON item(created_at, id)")
        db.execSQL("CREATE TABLE IF NOT EXISTS change_operation (id INTEGER PRIMARY KEY AUTOINCREMENT, transaction_id TEXT NOT NULL REFERENCES change_transaction(id) ON DELETE CASCADE, seq INTEGER NOT NULL, forward_sql TEXT NOT NULL, inverse_sql TEXT NOT NULL, forward_args TEXT, inverse_args TEXT, UNIQUE(transaction_id, seq))")
        db.execSQL("CREATE TABLE IF NOT EXISTS rule_stat (package_name TEXT NOT NULL REFERENCES capture_rule(package_name) ON DELETE CASCADE, day TEXT NOT NULL, captured INTEGER NOT NULL DEFAULT 0, keyword_hit INTEGER NOT NULL DEFAULT 0, generic_judged INTEGER NOT NULL DEFAULT 0, generic_kept INTEGER NOT NULL DEFAULT 0, PRIMARY KEY (package_name, day))")
        db.execSQL("CREATE TABLE IF NOT EXISTS reminder (item_id INTEGER NOT NULL UNIQUE REFERENCES item(id) ON DELETE CASCADE, trigger_at TEXT NOT NULL, request_code INTEGER NOT NULL UNIQUE, status TEXT NOT NULL DEFAULT 'scheduled')")
    }

    private fun upgradeToolsToV4(db: SQLiteDatabase) {
        val previousSequence = db.rawQuery("SELECT seq FROM sqlite_sequence WHERE name='tool'", null).use {
            if (it.moveToFirst()) it.getLong(0) else 0L
        }
        db.execSQL("ALTER TABLE tool RENAME TO tool_v3")
        db.execSQL(
            """
            CREATE TABLE tool (
              id INTEGER PRIMARY KEY AUTOINCREMENT,
              name TEXT NOT NULL,
              extensions_json TEXT NOT NULL DEFAULT '[]',
              description TEXT NOT NULL,
              script_path TEXT NOT NULL,
              status TEXT NOT NULL DEFAULT 'pending',
              last_used TEXT,
              use_count INTEGER NOT NULL DEFAULT 0,
              success_count INTEGER NOT NULL DEFAULT 0,
              failure_count INTEGER NOT NULL DEFAULT 0,
              sample_path TEXT,
              expected_sha256 TEXT,
              builtin INTEGER NOT NULL DEFAULT 0,
              predecessor_id INTEGER REFERENCES tool(id) ON DELETE SET NULL,
              approved_at TEXT,
              approved_by TEXT
            )
            """.trimIndent()
        )
        db.execSQL("INSERT INTO tool(id,name,extensions_json,description,script_path,status,last_used,use_count,success_count,failure_count,sample_path,expected_sha256,builtin) SELECT id,name,extensions_json,description,script_path,status,last_used,use_count,success_count,failure_count,sample_path,expected_sha256,builtin FROM tool_v3")
        db.execSQL("DROP TABLE tool_v3")
        db.execSQL("CREATE UNIQUE INDEX tool_one_normal_per_name ON tool(name) WHERE status='normal'")
        val sequence = maxOf(previousSequence, db.rawQuery("SELECT COALESCE(MAX(id),0) FROM tool", null).use { it.moveToFirst(); it.getLong(0) })
        db.execSQL("DELETE FROM sqlite_sequence WHERE name IN ('tool','tool_v3')")
        db.execSQL("INSERT INTO sqlite_sequence(name,seq) VALUES('tool',?)", arrayOf(sequence))
    }

    private fun changeTransactionColumns(db: SQLiteDatabase): Set<String> =
        db.rawQuery("PRAGMA table_info(change_transaction)", null).use { cursor ->
            buildSet {
                val name = cursor.getColumnIndexOrThrow("name")
                while (cursor.moveToNext()) add(cursor.getString(name))
            }
        }

    private fun createIndexesAndViews(db: SQLiteDatabase) {
        db.execSQL("CREATE INDEX idx_item_event       ON item(event_id)")
        db.execSQL("CREATE INDEX idx_item_type_next   ON item(type, next_occurrence)")
        db.execSQL("CREATE INDEX idx_item_due         ON item(due)")
        db.execSQL("CREATE INDEX idx_item_done        ON item(done) WHERE done = 0")
        db.execSQL("CREATE INDEX idx_item_alive       ON item(id) WHERE deleted_at IS NULL AND merged_into IS NULL")
        db.execSQL("CREATE INDEX idx_item_ai_created  ON item(ai_created) WHERE ai_created = 1")
        db.execSQL("CREATE INDEX idx_event_status     ON event(status)")
        db.execSQL("CREATE INDEX IF NOT EXISTS idx_item_parent ON item(parent_id, sort_order)")
        db.execSQL(
            """
            CREATE VIEW v_joined_item AS
            SELECT i.*, e.title AS event_title, e.category,
                   e.status AS event_status
            FROM item i LEFT JOIN event e ON i.event_id = e.id
            """.trimIndent()
        )
        db.execSQL(
            """
            CREATE VIEW v_event_summary AS
            SELECT e.id, e.title, e.category, e.status, e.start_at, e.end_at,
                   COUNT(i.id)                                        AS item_count,
                   SUM(CASE WHEN i.type='schedule' THEN 1 ELSE 0 END) AS schedule_count,
                   SUM(CASE WHEN i.type='task'     THEN 1 ELSE 0 END) AS task_count,
                   SUM(CASE WHEN i.type='task' AND i.done=1 THEN 1 ELSE 0 END) AS task_done,
                   SUM(CASE WHEN i.type='task' AND i.done=0 THEN 1 ELSE 0 END) AS task_open
            FROM event e
            LEFT JOIN item i ON i.event_id = e.id
                 AND i.deleted_at IS NULL AND i.merged_into IS NULL
            GROUP BY e.id
            """.trimIndent()
        )
    }

    companion object {
        const val DATABASE_NAME = "schedule.db"
        const val DATABASE_VERSION = 14
    }
}
