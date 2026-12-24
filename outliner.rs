use serde::{Deserialize, Serialize};
use std::{
    fs,
    io::{self, Read, Write},
    path::Path,
};

const MAX_ROWS: usize = 4000;
const MAX_DEPTH: u8 = 24;
const MAX_BYTES: u64 = 24 * 1024 * 1024;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
struct Node {
    id: u32,
    depth: u8,
    text: String,
    folded: bool,
}

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq, Eq)]
struct Outline {
    version: u32,
    next: u32,
    nodes: Vec<Node>,
}
impl Default for Outline {
    fn default() -> Self {
        Self {
            version: 1,
            next: 1,
            nodes: Vec::new(),
        }
    }
}

#[derive(Debug, Deserialize)]
#[serde(tag = "action", rename_all = "snake_case")]
enum Action {
    Show,
    ExportText,
    Add { parent: Option<u32>, text: String },
    Edit { id: u32, text: String },
    Toggle { id: u32 },
    Indent { id: u32 },
    Outdent { id: u32 },
    Delete { id: u32 },
}

#[derive(Serialize)]
struct Row<'a> {
    #[serde(flatten)]
    node: &'a Node,
    children: bool,
    can_indent: bool,
}

impl Outline {
    fn validate(&self) -> bool {
        if self.version != 1 || self.next == 0 || self.nodes.len() > MAX_ROWS {
            return false;
        }
        let mut ids = std::collections::HashSet::new();
        let mut allowed_depth = 0;
        self.nodes.iter().all(|n| {
            if n.depth > allowed_depth
                || n.depth > MAX_DEPTH
                || n.id == 0
                || n.id >= self.next
                || !ids.insert(n.id)
                || clean_text(&n.text).is_err()
            {
                return false;
            }
            allowed_depth = n.depth + 1;
            true
        })
    }
    fn idx(&self, id: u32) -> Result<usize, &'static str> {
        self.nodes
            .iter()
            .position(|n| n.id == id)
            .ok_or("That item no longer exists.")
    }
    fn end(&self, i: usize) -> usize {
        let depth = self.nodes[i].depth;
        i + 1
            + self.nodes[i + 1..]
                .iter()
                .take_while(|n| n.depth > depth)
                .count()
    }
    fn previous_sibling(&self, i: usize) -> Option<usize> {
        let d = self.nodes[i].depth;
        (0..i)
            .rev()
            .find(|&j| self.nodes[j].depth <= d)
            .filter(|&j| self.nodes[j].depth == d)
    }
    fn can_indent(&self, i: usize, end: usize) -> bool {
        self.previous_sibling(i).is_some() && self.nodes[i..end].iter().all(|n| n.depth < MAX_DEPTH)
    }
    fn apply(&mut self, action: Action) -> Result<Option<u32>, &'static str> {
        match action {
            Action::Show | Action::ExportText => Ok(None),
            Action::Add { parent, text } => {
                let text = clean_text(&text)?.to_owned();
                if self.nodes.len() == MAX_ROWS {
                    return Err("This outline has reached 4,000 items.");
                }
                let (i, d) = match parent {
                    None => (self.nodes.len(), 0),
                    Some(id) => {
                        let p = self.idx(id)?;
                        let d = self.nodes[p].depth + 1;
                        if d > MAX_DEPTH {
                            return Err("This item is already at the deepest level.");
                        }
                        (self.end(p), d)
                    }
                };
                let id = self.next;
                self.next = id.checked_add(1).ok_or("No more item IDs are available.")?;
                if let Some(p) = parent {
                    let j = self.idx(p)?;
                    self.nodes[j].folded = false;
                }
                self.nodes.insert(
                    i,
                    Node {
                        id,
                        depth: d,
                        text,
                        folded: false,
                    },
                );
                Ok(Some(id))
            }
            Action::Edit { id, text } => {
                let i = self.idx(id)?;
                self.nodes[i].text = clean_text(&text)?.to_owned();
                Ok(Some(id))
            }
            Action::Toggle { id } => {
                let i = self.idx(id)?;
                if self.end(i) > i + 1 {
                    self.nodes[i].folded ^= true;
                }
                Ok(Some(id))
            }
            Action::Indent { id } => {
                let i = self.idx(id)?;
                let end = self.end(i);
                if !self.can_indent(i, end) {
                    return Err("This item can't be indented.");
                }
                if let Some(p) = self.previous_sibling(i) {
                    self.nodes[p].folded = false;
                }
                for n in &mut self.nodes[i..end] {
                    n.depth += 1;
                }
                Ok(Some(id))
            }
            Action::Outdent { id } => {
                let i = self.idx(id)?;
                let d = self.nodes[i].depth;
                let p = (0..i)
                    .rev()
                    .find(|&j| self.nodes[j].depth < d)
                    .ok_or("This is already a top-level item.")?;
                let insert = self.end(p);
                let end = self.end(i);
                let mut moved: Vec<_> = self.nodes.drain(i..end).collect();
                for n in &mut moved {
                    n.depth -= 1;
                }
                let at = insert - moved.len();
                self.nodes.splice(at..at, moved);
                if self.end(p) == p + 1 {
                    self.nodes[p].folded = false;
                }
                Ok(Some(id))
            }
            Action::Delete { id } => {
                let i = self.idx(id)?;
                let d = self.nodes[i].depth;
                let p = (0..i).rev().find(|&j| self.nodes[j].depth < d);
                let end = self.end(i);
                self.nodes.drain(i..end);
                if let Some(p) = p {
                    if self.end(p) == p + 1 {
                        self.nodes[p].folded = false;
                    }
                }
                Ok(p.map(|p| self.nodes[p].id))
            }
        }
    }
    fn export_text(&self) -> String {
        let mut text = String::new();
        for node in &self.nodes {
            let indent = "  ".repeat(usize::from(node.depth));
            for (i, line) in node.text.lines().enumerate() {
                text.push_str(&indent);
                text.push_str(if i == 0 { "- " } else { "  " });
                text.push_str(line);
                text.push('\n');
            }
        }
        text
    }
    fn visible(&self) -> Vec<Row<'_>> {
        let mut result = Vec::new();
        let mut i = 0;
        while i < self.nodes.len() {
            let node = &self.nodes[i];
            let end = self.end(i);
            result.push(Row {
                node,
                children: end > i + 1,
                can_indent: self.can_indent(i, end),
            });
            i = if node.folded { end } else { i + 1 };
        }
        result
    }
}
fn clean_text(text: &str) -> Result<&str, &'static str> {
    let text = text.trim();
    if text.is_empty() {
        return Err("Write something for this item.");
    }
    if text.chars().count() > 1000 {
        return Err("Keep each item to 1,000 characters.");
    }
    Ok(text)
}
fn load(path: &Path) -> io::Result<Outline> {
    let file = match fs::File::open(path) {
        Ok(file) => file,
        Err(e) if e.kind() == io::ErrorKind::NotFound => return Ok(Outline::default()),
        Err(e) => return Err(e),
    };
    let mut bytes = Vec::new();
    file.take(MAX_BYTES + 1).read_to_end(&mut bytes)?;
    if bytes.len() as u64 > MAX_BYTES {
        return Err(io::ErrorKind::InvalidData.into());
    }
    let outline: Outline = serde_json::from_slice(&bytes)?;
    if !outline.validate() {
        return Err(io::ErrorKind::InvalidData.into());
    }
    Ok(outline)
}
fn save(path: &Path, outline: &Outline) -> io::Result<()> {
    let pending = path.with_extension("pending");
    let result = (|| {
        let mut file = fs::File::create(&pending)?;
        serde_json::to_writer(&mut file, outline)?;
        file.flush()?;
        if file.metadata()?.len() > MAX_BYTES {
            return Err(io::ErrorKind::InvalidData.into());
        }
        file.sync_all()?;
        fs::rename(&pending, path)
    })();
    if result.is_err() {
        let _ = fs::remove_file(pending);
    }
    result
}
pub fn request(path: &Path, encoded: &[u8]) -> Result<Vec<u8>, &'static str> {
    let action = serde_json::from_slice(encoded).map_err(|_| "Unknown outline action.")?;
    let changed = !matches!(action, Action::Show | Action::ExportText);
    let mut outline = load(path)
        .map_err(|_| "Your saved outline couldn't be loaded. The original file was left alone.")?;
    if matches!(action, Action::ExportText) {
        return serde_json::to_vec(&serde_json::json!({"text": outline.export_text()}))
            .map_err(|_| "Couldn't export the outline.");
    }
    let selected = outline.apply(action)?;
    if changed {
        save(path, &outline)
            .map_err(|_| "Couldn't save that change. Your outline was left as it was.")?;
    }
    let rows = outline.visible();
    serde_json::to_vec(
        &serde_json::json!({"rows": rows, "count": outline.nodes.len(), "selected": selected}),
    )
    .map_err(|_| "Couldn't display the outline.")
}
#[cfg(target_os = "android")]
mod android {
    use super::*;
    use jni::{
        objects::{JByteArray, JClass, JString},
        sys::jbyteArray,
        JNIEnv,
    };

    #[no_mangle]
    pub extern "system" fn Java_dev_outliner_rust_MainActivity_outline<'local>(
        mut env: JNIEnv<'local>,
        _class: JClass<'local>,
        file: JString<'local>,
        command: JByteArray<'local>,
    ) -> jbyteArray {
        let result = std::panic::catch_unwind(std::panic::AssertUnwindSafe(|| {
            let path: String = env
                .get_string(&file)
                .map_err(|_| "Can't open the app's storage.")?
                .into();
            let command = env
                .convert_byte_array(&command)
                .map_err(|_| "Can't read the outline action.")?;
            request(Path::new(&path), &command)
        }))
        .unwrap_or(Err("The outline engine stopped unexpectedly."));
        let bytes = result.unwrap_or_else(|message| {
            serde_json::json!({"error": message})
                .to_string()
                .into_bytes()
        });
        env.byte_array_from_slice(&bytes)
            .map_or(std::ptr::null_mut(), |a| a.into_raw())
    }
}
#[cfg(test)]
mod tests;
