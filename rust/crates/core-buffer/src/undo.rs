//! Transaction-based Undo/Redo stack with 400 ms sequential-typing coalescing.

use crate::selection::SelectionSet;

const COALESCE_WINDOW_MS: u64 = 400;

/// Atomic text replacement ordered ascending by `start_byte` in pre-transaction coordinates.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct TextEdit {
    pub start_byte: usize,
    pub deleted: String,
    pub inserted: String,
}

/// Reversible multi-cursor editing transaction.
#[derive(Clone, Debug, Eq, PartialEq)]
pub struct Transaction {
    pub edits: Vec<TextEdit>,
    pub before: SelectionSet,
    pub after: SelectionSet,
    pub timestamp_ms: u64,
    pub coalescable: bool,
    /// Se deshace y se rehace a la vez que la de antes.
    pub joins_previous: bool,
}

/// Bounded undo/redo history supporting coalescing of sequential typing and deletions.
#[derive(Clone, Debug, Default)]
pub struct UndoHistory {
    undo_stack: Vec<Transaction>,
    redo_stack: Vec<Transaction>,
}

impl UndoHistory {
    /// Cambia lo que queda seleccionado tras la última edición.
    pub fn amend_selection(&mut self, after: &SelectionSet) {
        if let Some(last) = self.undo_stack.last_mut() {
            last.after = after.clone();
        }
    }

    /// Une la última edición a la anterior: para quien escribe son una sola.
    pub fn join_last(&mut self) {
        if self.undo_stack.len() > 1 {
            if let Some(last) = self.undo_stack.last_mut() {
                last.joins_previous = true;
            }
        }
    }

    pub fn redo_joins(&self) -> bool {
        self.redo_stack.last().is_some_and(|tx| tx.joins_previous)
    }

    pub fn push(&mut self, tx: Transaction) {
        self.redo_stack.clear();
        if let Some(last) = self.undo_stack.last_mut() {
            if can_coalesce(last, &tx) {
                coalesce(last, tx);
                return;
            }
        }
        self.undo_stack.push(tx);
        if self.undo_stack.len() > 2000 {
            self.undo_stack.remove(0);
        }
    }

    pub fn pop_undo(&mut self) -> Option<Transaction> {
        let tx = self.undo_stack.pop()?;
        self.redo_stack.push(tx.clone());
        Some(tx)
    }

    pub fn pop_redo(&mut self) -> Option<Transaction> {
        let tx = self.redo_stack.pop()?;
        self.undo_stack.push(tx.clone());
        Some(tx)
    }

    pub fn clear(&mut self) {
        self.undo_stack.clear();
        self.redo_stack.clear();
    }
}

fn can_coalesce(prev: &Transaction, next: &Transaction) -> bool {
    if !prev.coalescable || !next.coalescable {
        return false;
    }
    if prev.edits.len() != 1 || next.edits.len() != 1 {
        return false;
    }
    if prev.after.ranges.len() != 1 || next.after.ranges.len() != 1 {
        return false;
    }
    if next.timestamp_ms.saturating_sub(prev.timestamp_ms) > COALESCE_WINDOW_MS {
        return false;
    }

    let pe = &prev.edits[0];
    let ne = &next.edits[0];

    // Coalesce contiguous sequential insertions without crossing whitespace/newlines.
    if pe.deleted.is_empty() && ne.deleted.is_empty() {
        let contiguous = ne.start_byte == pe.start_byte + pe.inserted.len();
        let no_break = !ne.inserted.contains('\n')
            && !pe.inserted.ends_with(' ')
            && !ne.inserted.starts_with(' ');
        return contiguous && no_break;
    }

    // Coalesce contiguous backspace deletions without crossing newlines.
    if pe.inserted.is_empty() && ne.inserted.is_empty() {
        let backspace_contiguous = ne.start_byte + ne.deleted.len() == pe.start_byte;
        let forward_contiguous = ne.start_byte == pe.start_byte;
        let no_newline = !pe.deleted.contains('\n') && !ne.deleted.contains('\n');
        return (backspace_contiguous || forward_contiguous) && no_newline;
    }

    false
}

fn coalesce(prev: &mut Transaction, next: Transaction) {
    let ne = next.edits.into_iter().next().expect("checked len == 1");
    let pe = &mut prev.edits[0];

    if pe.deleted.is_empty() && ne.deleted.is_empty() {
        pe.inserted.push_str(&ne.inserted);
    } else if ne.start_byte + ne.deleted.len() == pe.start_byte {
        let mut combined = ne.deleted;
        combined.push_str(&pe.deleted);
        pe.start_byte = ne.start_byte;
        pe.deleted = combined;
    } else {
        pe.deleted.push_str(&ne.deleted);
    }

    prev.after = next.after;
    prev.timestamp_ms = next.timestamp_ms;
}
