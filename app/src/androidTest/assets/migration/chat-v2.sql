-- Schema from 0359219, before the Notify migration.
CREATE TABLE chat_session(
    id TEXT PRIMARY KEY NOT NULL,
    title TEXT NOT NULL,
    created_at INTEGER NOT NULL,
    updated_at INTEGER NOT NULL
);

CREATE TABLE chat_message(
    id INTEGER PRIMARY KEY AUTOINCREMENT,
    session_id TEXT NOT NULL REFERENCES chat_session(id) ON DELETE CASCADE,
    role TEXT NOT NULL CHECK(role IN ('user','assistant')),
    content TEXT NOT NULL,
    events_json TEXT NOT NULL,
    complete INTEGER NOT NULL CHECK(complete IN (0,1)),
    created_at INTEGER NOT NULL,
    attachment_name TEXT,
    attachment_content TEXT,
    tool_history TEXT NOT NULL DEFAULT '[]'
);

CREATE INDEX chat_message_session_order ON chat_message(session_id,id);
