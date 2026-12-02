//! List/item store. Every write bumps the global `rev` counter inside its transaction.
//! Errors are `anyhow::Error`; unknown ids give an error, never a panic.

use anyhow::{Context, Result, anyhow};
use serde::{Deserialize, Serialize};
use sqlx::{Row, Sqlite, SqlitePool, Transaction, sqlite::SqliteRow};

use crate::matching::key as name_key;

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct List {
    pub id: String,
    pub name: String,
    pub rev: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub deleted_at: Option<i64>,
}

#[derive(Serialize, Deserialize, Clone, Debug, PartialEq)]
pub struct Item {
    pub id: String,
    pub list_id: String,
    pub text: String,
    pub done: bool,
    pub due_date: Option<String>,
    pub notes: Option<String>,
    pub position: f64,
    pub rev: i64,
    pub created_at: i64,
    pub updated_at: i64,
    pub deleted_at: Option<i64>,
}

#[derive(Debug, PartialEq)]
pub enum CreateOutcome {
    Created(List),
    Exists(List),
}

pub(crate) fn now_ms() -> i64 {
    std::time::SystemTime::now()
        .duration_since(std::time::UNIX_EPOCH)
        .map(|d| d.as_millis() as i64)
        .unwrap_or(0)
}

pub(crate) fn new_id() -> String {
    uuid::Uuid::now_v7().to_string()
}

pub(crate) async fn next_rev(tx: &mut Transaction<'_, Sqlite>) -> Result<i64> {
    let rev: i64 =
        sqlx::query_scalar("UPDATE meta SET value = value + 1 WHERE key = 'rev' RETURNING value")
            .fetch_one(&mut **tx)
            .await
            .context("bumping rev")?;
    Ok(rev)
}

pub(crate) fn list_from(r: &SqliteRow) -> List {
    List {
        id: r.get("id"),
        name: r.get("name"),
        rev: r.get("rev"),
        created_at: r.get("created_at"),
        updated_at: r.get("updated_at"),
        deleted_at: r.get("deleted_at"),
    }
}

pub(crate) fn item_from(r: &SqliteRow) -> Item {
    Item {
        id: r.get("id"),
        list_id: r.get("list_id"),
        text: r.get("text"),
        done: r.get::<i64, _>("done") != 0,
        due_date: r.get("due_date"),
        notes: r.get("notes"),
        position: r.get("position"),
        rev: r.get("rev"),
        created_at: r.get("created_at"),
        updated_at: r.get("updated_at"),
        deleted_at: r.get("deleted_at"),
    }
}

async fn live_list_rows(tx: &mut Transaction<'_, Sqlite>) -> Result<Vec<List>> {
    let rows = sqlx::query("SELECT * FROM lists WHERE deleted_at IS NULL ORDER BY created_at, id")
        .fetch_all(&mut **tx)
        .await?;
    Ok(rows.iter().map(list_from).collect())
}

pub async fn create_list(pool: &SqlitePool, name: &str) -> Result<CreateOutcome> {
    let name = name.trim();
    if name.is_empty() {
        return Err(anyhow!("list name must not be empty"));
    }
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let key = name_key(name);
    if let Some(existing) = live_list_rows(&mut tx)
        .await?
        .into_iter()
        .find(|l| name_key(&l.name) == key)
    {
        return Ok(CreateOutcome::Exists(existing));
    }
    let rev = next_rev(&mut tx).await?;
    let now = now_ms();
    let list = List {
        id: new_id(),
        name: name.to_string(),
        rev,
        created_at: now,
        updated_at: now,
        deleted_at: None,
    };
    sqlx::query(
        "INSERT INTO lists (id, name, rev, created_at, updated_at, deleted_at) VALUES (?, ?, ?, ?, ?, NULL)",
    )
    .bind(&list.id)
    .bind(&list.name)
    .bind(list.rev)
    .bind(list.created_at)
    .bind(list.updated_at)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;
    Ok(CreateOutcome::Created(list))
}

/// Live lists with their open (not done, not deleted) item counts.
pub async fn live_lists(pool: &SqlitePool) -> Result<Vec<(List, i64)>> {
    let rows = sqlx::query(
        "SELECT l.*, (SELECT COUNT(*) FROM items i
                      WHERE i.list_id = l.id AND i.deleted_at IS NULL AND i.done = 0) AS open_count
         FROM lists l WHERE l.deleted_at IS NULL ORDER BY l.created_at, l.id",
    )
    .fetch_all(pool)
    .await?;
    Ok(rows
        .iter()
        .map(|r| (list_from(r), r.get::<i64, _>("open_count")))
        .collect())
}

pub async fn add_item(
    pool: &SqlitePool,
    list_id: &str,
    text: &str,
    due_date: Option<&str>,
    notes: Option<&str>,
) -> Result<Item> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let live: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM lists WHERE id = ? AND deleted_at IS NULL")
            .bind(list_id)
            .fetch_optional(&mut *tx)
            .await?;
    if live.is_none() {
        return Err(anyhow!("unknown list {list_id}"));
    }
    let max: Option<f64> = sqlx::query_scalar("SELECT MAX(position) FROM items WHERE list_id = ?")
        .bind(list_id)
        .fetch_one(&mut *tx)
        .await?;
    let rev = next_rev(&mut tx).await?;
    let now = now_ms();
    let item = Item {
        id: new_id(),
        list_id: list_id.to_string(),
        text: text.to_string(),
        done: false,
        due_date: due_date.map(str::to_string),
        notes: notes.map(str::to_string),
        position: max.unwrap_or(0.0) + 1.0,
        rev,
        created_at: now,
        updated_at: now,
        deleted_at: None,
    };
    sqlx::query(
        "INSERT INTO items (id, list_id, text, done, due_date, notes, position, rev, created_at, updated_at, deleted_at)
         VALUES (?, ?, ?, 0, ?, ?, ?, ?, ?, ?, NULL)",
    )
    .bind(&item.id)
    .bind(&item.list_id)
    .bind(&item.text)
    .bind(&item.due_date)
    .bind(&item.notes)
    .bind(item.position)
    .bind(item.rev)
    .bind(item.created_at)
    .bind(item.updated_at)
    .execute(&mut *tx)
    .await?;
    tx.commit().await?;
    Ok(item)
}

/// Live items of a list ordered by position; done items only when `include_done`.
pub async fn open_items(pool: &SqlitePool, list_id: &str, include_done: bool) -> Result<Vec<Item>> {
    let rows = sqlx::query(
        "SELECT * FROM items WHERE list_id = ? AND deleted_at IS NULL AND (? OR done = 0)
         ORDER BY position, id",
    )
    .bind(list_id)
    .bind(include_done)
    .fetch_all(pool)
    .await?;
    Ok(rows.iter().map(item_from).collect())
}

pub async fn set_done(pool: &SqlitePool, item_id: &str, done: bool) -> Result<Item> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let rev = {
        let exists: Option<i64> =
            sqlx::query_scalar("SELECT 1 FROM items WHERE id = ? AND deleted_at IS NULL")
                .bind(item_id)
                .fetch_optional(&mut *tx)
                .await?;
        if exists.is_none() {
            return Err(anyhow!("unknown item {item_id}"));
        }
        next_rev(&mut tx).await?
    };
    sqlx::query("UPDATE items SET done = ?, rev = ?, updated_at = ? WHERE id = ?")
        .bind(done)
        .bind(rev)
        .bind(now_ms())
        .bind(item_id)
        .execute(&mut *tx)
        .await?;
    let row = sqlx::query("SELECT * FROM items WHERE id = ?")
        .bind(item_id)
        .fetch_one(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(item_from(&row))
}

pub async fn delete_item(pool: &SqlitePool, item_id: &str) -> Result<()> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let exists: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM items WHERE id = ? AND deleted_at IS NULL")
            .bind(item_id)
            .fetch_optional(&mut *tx)
            .await?;
    if exists.is_none() {
        return Err(anyhow!("unknown item {item_id}"));
    }
    let rev = next_rev(&mut tx).await?;
    let now = now_ms();
    sqlx::query("UPDATE items SET deleted_at = ?, updated_at = ?, rev = ? WHERE id = ?")
        .bind(now)
        .bind(now)
        .bind(rev)
        .bind(item_id)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(())
}

/// Tombstones the list and every live item in it; each row gets its own rev.
pub async fn delete_list(pool: &SqlitePool, list_id: &str) -> Result<()> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let exists: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM lists WHERE id = ? AND deleted_at IS NULL")
            .bind(list_id)
            .fetch_optional(&mut *tx)
            .await?;
    if exists.is_none() {
        return Err(anyhow!("unknown list {list_id}"));
    }
    let now = now_ms();
    let item_ids: Vec<String> = sqlx::query_scalar(
        "SELECT id FROM items WHERE list_id = ? AND deleted_at IS NULL ORDER BY position, id",
    )
    .bind(list_id)
    .fetch_all(&mut *tx)
    .await?;
    for id in item_ids {
        let rev = next_rev(&mut tx).await?;
        sqlx::query("UPDATE items SET deleted_at = ?, updated_at = ?, rev = ? WHERE id = ?")
            .bind(now)
            .bind(now)
            .bind(rev)
            .bind(id)
            .execute(&mut *tx)
            .await?;
    }
    let rev = next_rev(&mut tx).await?;
    sqlx::query("UPDATE lists SET deleted_at = ?, updated_at = ?, rev = ? WHERE id = ?")
        .bind(now)
        .bind(now)
        .bind(rev)
        .bind(list_id)
        .execute(&mut *tx)
        .await?;
    tx.commit().await?;
    Ok(())
}

#[derive(Debug, PartialEq, Eq)]
pub enum Applied {
    Applied,
    /// The server row is tombstoned, or the item's list is tombstoned or unknown.
    IgnoredTombstoned,
    /// Content matches the server row exactly; no new rev.
    Unchanged,
    /// An edit would give the row a name or key another live row already has.
    IgnoredClash,
}

/// Applies one phone-pushed item inside the caller's transaction. The client's
/// `rev`, `created_at` and `updated_at` are ignored; a pushed `deleted_at` only
/// means "delete" and the server stamps its own time.
pub async fn apply_pushed_item(tx: &mut Transaction<'_, Sqlite>, item: &Item) -> Result<Applied> {
    let list_live: Option<i64> =
        sqlx::query_scalar("SELECT 1 FROM lists WHERE id = ? AND deleted_at IS NULL")
            .bind(&item.list_id)
            .fetch_optional(&mut **tx)
            .await?;
    if list_live.is_none() {
        return Ok(Applied::IgnoredTombstoned);
    }
    let existing = sqlx::query("SELECT * FROM items WHERE id = ?")
        .bind(&item.id)
        .fetch_optional(&mut **tx)
        .await?
        .map(|r| item_from(&r));
    let want_deleted = item.deleted_at.is_some();
    if let Some(cur) = existing {
        if cur.deleted_at.is_some() {
            return Ok(Applied::IgnoredTombstoned);
        }
        let same = cur.list_id == item.list_id
            && cur.text == item.text
            && cur.done == item.done
            && cur.due_date == item.due_date
            && cur.notes == item.notes
            && cur.position == item.position
            && !want_deleted;
        if same {
            return Ok(Applied::Unchanged);
        }
        let rev = next_rev(tx).await?;
        let now = now_ms();
        sqlx::query(
            "UPDATE items SET list_id = ?, text = ?, done = ?, due_date = ?, notes = ?, position = ?,
             rev = ?, updated_at = ?, deleted_at = ? WHERE id = ?",
        )
        .bind(&item.list_id)
        .bind(&item.text)
        .bind(item.done)
        .bind(&item.due_date)
        .bind(&item.notes)
        .bind(item.position)
        .bind(rev)
        .bind(now)
        .bind(want_deleted.then_some(now))
        .bind(&item.id)
        .execute(&mut **tx)
        .await?;
        return Ok(Applied::Applied);
    }
    let rev = next_rev(tx).await?;
    let now = now_ms();
    sqlx::query(
        "INSERT INTO items (id, list_id, text, done, due_date, notes, position, rev, created_at, updated_at, deleted_at)
         VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, ?)",
    )
    .bind(&item.id)
    .bind(&item.list_id)
    .bind(&item.text)
    .bind(item.done)
    .bind(&item.due_date)
    .bind(&item.notes)
    .bind(item.position)
    .bind(rev)
    .bind(now)
    .bind(now)
    .bind(want_deleted.then_some(now))
    .execute(&mut **tx)
    .await?;
    Ok(Applied::Applied)
}

/// Everything (tombstones included) with rev > since, plus the highest rev returned (or `since`).
pub async fn changes_since(pool: &SqlitePool, since: i64) -> Result<(i64, Vec<List>, Vec<Item>)> {
    let mut tx = pool.begin_with("BEGIN IMMEDIATE").await?;
    let lists: Vec<List> = sqlx::query("SELECT * FROM lists WHERE rev > ? ORDER BY rev")
        .bind(since)
        .fetch_all(&mut *tx)
        .await?
        .iter()
        .map(list_from)
        .collect();
    let items: Vec<Item> = sqlx::query("SELECT * FROM items WHERE rev > ? ORDER BY rev")
        .bind(since)
        .fetch_all(&mut *tx)
        .await?
        .iter()
        .map(item_from)
        .collect();
    tx.commit().await?;
    let max = lists
        .iter()
        .map(|l: &List| l.rev)
        .chain(items.iter().map(|i: &Item| i.rev))
        .max()
        .unwrap_or(since);
    Ok((max, lists, items))
}

#[cfg(test)]
mod tests {
    use super::*;
    use crate::open_memory_db;

    async fn created(pool: &SqlitePool, name: &str) -> List {
        match create_list(pool, name).await.unwrap() {
            CreateOutcome::Created(l) => l,
            CreateOutcome::Exists(_) => panic!("expected Created"),
        }
    }

    #[tokio::test]
    async fn rev_increases_on_every_write() {
        let pool = open_memory_db().await.unwrap();
        let l = created(&pool, "Shopping list").await;
        let i = add_item(&pool, &l.id, "milk", None, None).await.unwrap();
        let d = set_done(&pool, &i.id, true).await.unwrap();
        delete_item(&pool, &i.id).await.unwrap();
        let (max, _, items) = changes_since(&pool, 0).await.unwrap();
        assert!(l.rev < i.rev && i.rev < d.rev && d.rev < items[0].rev);
        assert_eq!(max, items[0].rev);
    }

    #[tokio::test]
    async fn delete_list_tombstones_items_with_own_rev() {
        let pool = open_memory_db().await.unwrap();
        let l = created(&pool, "Shopping").await;
        add_item(&pool, &l.id, "a", None, None).await.unwrap();
        add_item(&pool, &l.id, "b", None, None).await.unwrap();
        let (before, _, _) = changes_since(&pool, 0).await.unwrap();
        delete_list(&pool, &l.id).await.unwrap();
        let (max, lists, items) = changes_since(&pool, before).await.unwrap();
        assert_eq!(max, before + 3);
        assert_eq!(lists.len(), 1);
        assert!(lists[0].deleted_at.is_some());
        assert_eq!(items.len(), 2);
        assert!(items.iter().all(|i| i.deleted_at.is_some()));
        assert_ne!(items[0].rev, items[1].rev);
        assert!(live_lists(&pool).await.unwrap().is_empty());
    }

    #[tokio::test]
    async fn create_list_existing_name_returns_exists() {
        let pool = open_memory_db().await.unwrap();
        let l = created(&pool, "Shopping list").await;
        match create_list(&pool, "shopping").await.unwrap() {
            CreateOutcome::Exists(e) => assert_eq!(e.id, l.id),
            CreateOutcome::Created(_) => panic!("expected Exists"),
        }
    }

    #[tokio::test]
    async fn create_list_after_delete_makes_new() {
        let pool = open_memory_db().await.unwrap();
        let l = created(&pool, "Shopping").await;
        delete_list(&pool, &l.id).await.unwrap();
        let n = created(&pool, "Shopping").await;
        assert_ne!(n.id, l.id);
    }

    #[tokio::test]
    async fn changes_since_includes_tombstones() {
        let pool = open_memory_db().await.unwrap();
        let l = created(&pool, "Todo").await;
        let i = add_item(&pool, &l.id, "x", None, None).await.unwrap();
        delete_item(&pool, &i.id).await.unwrap();
        let (_, _, items) = changes_since(&pool, l.rev).await.unwrap();
        assert_eq!(items.len(), 1);
        assert!(items[0].deleted_at.is_some());
    }

    #[tokio::test]
    async fn create_list_todo_exists_when_to_do_live() {
        let pool = open_memory_db().await.unwrap();
        created(&pool, "To-do").await;
        assert!(matches!(
            create_list(&pool, "Todo").await.unwrap(),
            CreateOutcome::Exists(_)
        ));
    }

    #[tokio::test]
    async fn changes_since_returns_since_when_nothing_new() {
        let pool = open_memory_db().await.unwrap();
        let l = created(&pool, "Todo").await;
        let (max, lists, items) = changes_since(&pool, l.rev).await.unwrap();
        assert_eq!(max, l.rev);
        assert!(lists.is_empty() && items.is_empty());
        let (max, ..) = changes_since(&pool, 99).await.unwrap();
        assert_eq!(max, 99);
    }

    #[tokio::test]
    async fn concurrent_writes_on_file_pool_all_succeed() {
        let path = std::env::temp_dir().join(format!("alfred-test-{}.db", new_id()));
        let pool = crate::open_db(&path).await.unwrap();
        let l = created(&pool, "Todo").await;
        let mut handles = Vec::new();
        for n in 0..10 {
            let pool = pool.clone();
            let lid = l.id.clone();
            handles.push(tokio::spawn(async move {
                add_item(&pool, &lid, &format!("item {n}"), None, None).await
            }));
        }
        let mut revs = Vec::new();
        for h in handles {
            revs.push(h.await.unwrap().unwrap().rev);
        }
        revs.sort();
        revs.dedup();
        assert_eq!(revs.len(), 10);
        pool.close().await;
        for ext in ["", "-wal", "-shm"] {
            let _ = std::fs::remove_file(format!("{}{ext}", path.display()));
        }
    }

    #[tokio::test]
    async fn positions_open_items_and_counts() {
        let pool = open_memory_db().await.unwrap();
        let l = created(&pool, "Todo").await;
        let a = add_item(&pool, &l.id, "a", Some("2026-12-25"), Some("n"))
            .await
            .unwrap();
        let b = add_item(&pool, &l.id, "b", None, None).await.unwrap();
        assert_eq!(a.position, 1.0);
        assert_eq!(b.position, 2.0);
        assert_eq!(a.due_date.as_deref(), Some("2026-12-25"));
        set_done(&pool, &a.id, true).await.unwrap();
        assert_eq!(open_items(&pool, &l.id, false).await.unwrap().len(), 1);
        assert_eq!(open_items(&pool, &l.id, true).await.unwrap().len(), 2);
        assert_eq!(live_lists(&pool).await.unwrap()[0].1, 1);
        delete_item(&pool, &b.id).await.unwrap();
        assert_eq!(open_items(&pool, &l.id, true).await.unwrap().len(), 1);
    }

    #[tokio::test]
    async fn unknown_ids_error() {
        let pool = open_memory_db().await.unwrap();
        assert!(add_item(&pool, "nope", "x", None, None).await.is_err());
        assert!(set_done(&pool, "nope", true).await.is_err());
        assert!(delete_item(&pool, "nope").await.is_err());
        assert!(delete_list(&pool, "nope").await.is_err());
    }
}
