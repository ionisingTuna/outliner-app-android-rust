use super::*;
use serde_json::{json, Value};

struct Store(std::path::PathBuf);
impl Store {
    fn new() -> Self {
        static SEQ: std::sync::atomic::AtomicUsize = std::sync::atomic::AtomicUsize::new(0);
        let d = std::env::temp_dir().join(format!(
            "outliner-test-{}-{}",
            std::process::id(),
            SEQ.fetch_add(1, std::sync::atomic::Ordering::Relaxed)
        ));
        fs::create_dir(&d).unwrap();
        Self(d)
    }
    fn path(&self) -> std::path::PathBuf {
        self.0.join("outline.json")
    }
    fn run(&self, change: Value) -> Value {
        serde_json::from_slice(
            &request(&self.path(), &serde_json::to_vec(&change).unwrap()).unwrap(),
        )
        .unwrap()
    }
    fn add(&self, parent: Option<u32>, text: &str) -> u32 {
        self.run(json!({"action":"add","parent":parent,"text":text}))["selected"]
            .as_u64()
            .unwrap() as u32
    }
    fn show(&self) -> Value {
        self.run(json!({"action":"show"}))
    }
    fn rows(&self) -> Vec<(u64, u64)> {
        self.show()["rows"]
            .as_array()
            .unwrap()
            .iter()
            .map(|row| (row["id"].as_u64().unwrap(), row["depth"].as_u64().unwrap()))
            .collect()
    }
}
impl Drop for Store {
    fn drop(&mut self) {
        let _ = fs::remove_dir_all(&self.0);
    }
}

#[test]
fn starts_empty_without_writing() {
    let file = Store::new();
    assert_eq!(file.show()["count"], 0);
    assert!(!file.path().exists());
}
#[test]
fn persists_unicode_multiline_edits() {
    let file = Store::new();
    let a = file.add(None, "A");
    file.run(json!({"action":"edit","id":a,"text":"  Grüße 🪴\nLine two  "}));
    assert_eq!(file.show()["rows"][0]["text"], "Grüße 🪴\nLine two");
}
#[test]
fn fold_hides_only_descendants_and_new_child_reopens_parent() {
    let f = Store::new();
    let a = f.add(None, "A");
    let b = f.add(Some(a), "B");
    let c = f.add(Some(b), "C");
    let d = f.add(None, "D");
    f.run(json!({"action":"toggle","id":a}));
    assert_eq!(f.rows(), [(a.into(), 0), (d.into(), 0)]);
    assert_eq!(f.show()["count"], 4);
    let e = f.add(Some(a), "E");
    assert_eq!(
        f.rows(),
        [
            (a.into(), 0),
            (b.into(), 1),
            (c.into(), 2),
            (e.into(), 1),
            (d.into(), 0)
        ]
    );
}
#[test]
fn indent_and_outdent_keep_descendants_and_sibling_order() {
    let f = Store::new();
    let a = f.add(None, "A");
    let b = f.add(None, "B");
    let c = f.add(Some(b), "C");
    let d = f.add(Some(a), "D");
    f.run(json!({"action":"indent","id":b}));
    assert_eq!(
        f.rows(),
        [(a.into(), 0), (d.into(), 1), (b.into(), 1), (c.into(), 2)]
    );
    f.run(json!({"action":"outdent","id":d}));
    assert_eq!(
        f.rows(),
        [(a.into(), 0), (b.into(), 1), (c.into(), 2), (d.into(), 0)]
    );
    f.run(json!({"action":"outdent","id":b}));
    assert_eq!(
        f.rows(),
        [(a.into(), 0), (b.into(), 0), (c.into(), 1), (d.into(), 0)]
    );
}
#[test]
fn deletes_entire_subtree_and_selects_parent() {
    let f = Store::new();
    let a = f.add(None, "A");
    let b = f.add(Some(a), "B");
    let _ = f.add(Some(b), "C");
    let d = f.add(None, "D");
    let result = f.run(json!({"action":"delete","id":b}));
    assert_eq!(result["selected"], a);
    assert_eq!(f.rows(), [(a.into(), 0), (d.into(), 0)]);
}
#[test]
fn rejected_edit_does_not_change_file() {
    let f = Store::new();
    let a = f.add(None, "Original");
    let before = fs::read(f.path()).unwrap();
    let body = json!({"action":"edit","id":a,"text":"  "}).to_string();
    assert!(request(&f.path(), body.as_bytes()).is_err());
    assert_eq!(fs::read(f.path()).unwrap(), before);
}
#[test]
fn corrupt_tree_is_never_replaced() {
    let f = Store::new();
    let corrupt =
        br#"{"version":1,"next":2,"nodes":[{"id":1,"depth":3,"text":"bad","folded":false}]}"#;
    fs::write(f.path(), corrupt).unwrap();
    assert!(request(&f.path(), br#"{"action":"add","text":"Hello"}"#).is_err());
    assert_eq!(fs::read(f.path()).unwrap(), corrupt);
}
#[test]
fn save_failure_keeps_last_complete_file() {
    let f = Store::new();
    let id = f.add(None, "Original");
    fs::create_dir(f.path().with_extension("pending")).unwrap();
    let body = json!({"action":"edit","id":id,"text":"Can't save"}).to_string();
    assert!(request(&f.path(), body.as_bytes()).is_err());
    assert_eq!(f.show()["rows"][0]["text"], "Original");
}
#[test]
fn refuses_to_exceed_depth_limit() {
    let f = Store::new();
    let mut parent = None;
    for _ in 0..=MAX_DEPTH {
        parent = Some(f.add(parent, "Nested"));
    }
    let body = json!({"action":"add","parent":parent,"text":"Too deep"}).to_string();
    assert!(request(&f.path(), body.as_bytes()).is_err());
    assert_eq!(f.show()["count"], MAX_DEPTH + 1);
}

#[test]
fn exports_folded_unicode_subtrees_without_changing_storage() {
    let store = Store::new();
    assert_eq!(store.run(json!({"action":"export_text"}))["text"], "");
    assert!(!store.path().exists());
    let id = store.add(None, "Pack\nMain bag");
    store.add(Some(id), "Grüße 🪴\nWater first");
    store.add(None, "Leave");
    store.run(json!({"action":"toggle","id":id}));
    let before = fs::read(store.path()).unwrap();
    assert_eq!(store.rows().len(), 2);
    assert_eq!(store.run(json!({"action":"export_text"}))["text"], "- Pack\n  Main bag\n  - Grüße 🪴\n    Water first\n- Leave\n");
    assert_eq!(fs::read(store.path()).unwrap(), before);
}
