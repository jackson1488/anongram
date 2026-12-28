use rusqlite::{params, Connection};
use serde_json::{json, Value};

pub(super) fn field_changes(before: &Value, after: &Value, fields: &[&str]) -> Vec<Value> {
    fields.iter().filter_map(|field| {
        (before[*field] != after[*field]).then(|| json!({"field": field}))
    }).collect()
}

pub(super) fn permission_changes(before: &Value, after: &Value) -> Vec<Value> {
    let keys: std::collections::BTreeSet<_> = before.as_object().into_iter()
        .chain(after.as_object()).flat_map(|map| map.keys()).collect();
    keys.into_iter().filter_map(|key| {
        let previous = before[key].as_bool();
        let next = after[key].as_bool();
        (previous != next).then(|| json!({"field": key, "enabled": next}))
    }).collect()
}

pub(super) fn record(
    conn: &Connection, group_id: &str, actor_id: &str, category: &str,
    event_type: &str, summary: &str, now: i64,
) -> rusqlite::Result<()> {
    record_with_changes(conn, group_id, actor_id, category, event_type, summary, now, &[])
}

pub(super) fn record_with_changes(
    conn: &Connection, group_id: &str, actor_id: &str, category: &str,
    event_type: &str, summary: &str, now: i64, changes: &[Value],
) -> rusqlite::Result<()> {
    conn.execute(
        "INSERT INTO group_events(group_id, actor_id, actor_name, category, event_type, summary, created_at, changes_json)
         VALUES(?1, ?2, COALESCE((SELECT display_name FROM accounts WHERE public_id = ?2), ''), ?3, ?4, ?5, ?6, ?7)",
        params![group_id, actor_id, category, event_type, summary, now, json!(changes).to_string()],
    )?;
    Ok(())
}
