//! Which rooms a room-list hand-over has to carry, worked out from ids alone.
//!
//! The page keeps the list it was last handed. A hand-over either replaces it whole (`full`) or carries
//! the rooms whose contents changed or that are new, each with the place it now sits at, and the ids
//! that left (`delta`). The page applies a delta by dropping the removed and the changed ids from the
//! list it holds, then putting the changed rooms back at their places, lowest place first. That rule
//! is written out again where the page applies it (`Account.kt`); the two must stay the same rule.
//!
//! A delta is only offered when applying it to the old ids gives exactly the new ids, checked here on
//! every hand-over: a reordering of rooms whose contents did not change, which the rule above cannot
//! say, falls back to the whole list instead of handing the page a list in the wrong order. A delta
//! carrying more than half the list is the whole list too: it saves nothing and the page's work is the
//! same either way.
//!
//! Nothing here needs the SDK or the browser, so the tests at the bottom run on their own:
//! `rustc --edition 2024 --test web/core/src/rooms_delta.rs`.

use std::collections::HashSet;

/// One delta hand-over: rooms to put back at their places, and ids that left.
#[derive(Debug, PartialEq)]
pub struct Delta {
    /// `(place in the new list, room id)`, lowest place first.
    pub changed: Vec<(usize, String)>,
    pub removed: Vec<String>,
}

/// The delta that turns `old` into `new`, or `None` where the whole list should go instead.
///
/// `dirty` names every room whose contents changed since `old` was handed over; a room that is new to
/// the list is carried whether or not it is named there. Rooms in `dirty` that are not in `new` are
/// removals like any other.
pub fn delta<S: AsRef<str>>(old: &[String], new: &[S], dirty: &HashSet<String>) -> Option<Delta> {
    if old.is_empty() {
        return None;
    }
    let held: HashSet<&str> = old.iter().map(String::as_str).collect();
    let now: HashSet<&str> = new.iter().map(|id| id.as_ref()).collect();
    let changed: Vec<(usize, String)> = new
        .iter()
        .enumerate()
        .filter(|(_, id)| dirty.contains(id.as_ref()) || !held.contains(id.as_ref()))
        .map(|(at, id)| (at, id.as_ref().to_owned()))
        .collect();
    if changed.len() * 2 > new.len() {
        return None;
    }
    let removed: Vec<String> = old.iter().filter(|id| !now.contains(id.as_str())).cloned().collect();
    let delta = Delta { changed, removed };
    let applied = apply(old, &delta);
    (applied.len() == new.len() && applied.iter().zip(new).all(|(held, now)| held == now.as_ref())).then_some(delta)
}

/// The list a delta makes of `old`, by the rule the page uses.
pub fn apply(old: &[String], delta: &Delta) -> Vec<String> {
    let mut out = old.to_vec();
    apply_in_place(&mut out, delta);
    out
}

/// The same, keeping the ids already held rather than copying every one of them anew.
pub fn apply_in_place(held: &mut Vec<String>, delta: &Delta) {
    let gone: HashSet<&str> = delta.removed.iter().chain(delta.changed.iter().map(|(_, id)| id)).map(String::as_str).collect();
    held.retain(|id| !gone.contains(id.as_str()));
    for (at, id) in &delta.changed {
        held.insert((*at).min(held.len()), id.clone());
    }
}

#[cfg(test)]
mod tests {
    use super::*;

    fn ids(list: &[&str]) -> Vec<String> {
        list.iter().map(|id| (*id).to_owned()).collect()
    }

    fn dirty(list: &[&str]) -> HashSet<String> {
        list.iter().map(|id| (*id).to_owned()).collect()
    }

    #[test]
    fn one_changed_room_of_many_is_one_room_carried() {
        let old: Vec<String> = (0..2777).map(|at| format!("!room{at}:example.org")).collect();
        let mut new = old.clone();
        // The changed room also moves to the top, as a new message moves it.
        let moved = new.remove(2000);
        new.insert(0, moved.clone());
        let delta = delta(&old, &new, &dirty(&[&moved])).expect("a delta");
        assert_eq!(delta.changed, vec![(0, moved)]);
        assert!(delta.removed.is_empty());
        assert_eq!(apply(&old, &delta), new);
    }

    #[test]
    fn nothing_changed_is_an_empty_delta() {
        let old = ids(&["!a:x", "!b:x"]);
        let delta = delta(&old, &old, &dirty(&[])).expect("a delta");
        assert!(delta.changed.is_empty() && delta.removed.is_empty());
        assert_eq!(apply(&old, &delta), old);
    }

    #[test]
    fn arrivals_and_leavings_are_carried() {
        let old = ids(&["!a:x", "!b:x", "!c:x", "!d:x", "!e:x", "!f:x"]);
        let new = ids(&["!new:x", "!a:x", "!c:x", "!d:x", "!e:x", "!f:x"]);
        let delta = delta(&old, &new, &dirty(&[])).expect("a delta");
        assert_eq!(delta.changed, vec![(0, "!new:x".to_owned())]);
        assert_eq!(delta.removed, ids(&["!b:x"]));
        assert_eq!(apply(&old, &delta), new);
    }

    #[test]
    fn a_reordering_of_unchanged_rooms_falls_back_to_the_whole_list() {
        let old = ids(&["!a:x", "!b:x", "!c:x"]);
        let new = ids(&["!c:x", "!a:x", "!b:x"]);
        assert_eq!(delta(&old, &new, &dirty(&[])), None);
    }

    #[test]
    fn more_than_half_changed_is_the_whole_list() {
        let old = ids(&["!a:x", "!b:x", "!c:x", "!d:x"]);
        assert_eq!(delta(&old, &old, &dirty(&["!a:x", "!b:x", "!c:x"])), None);
        // The first hand-over of all is the whole list, however small.
        assert_eq!(delta(&[], &old, &dirty(&[])), None);
        assert_eq!(delta(&old, &[] as &[String], &dirty(&[])).map(|delta| apply(&old, &delta)), Some(Vec::new()));
    }

    #[test]
    fn every_offered_delta_applies_to_exactly_the_new_list() {
        // A small deterministic shuffle of arrivals, leavings, moves and changes; whatever is
        // offered must land on the new list, and the rest must be refused for the whole list.
        let mut seed = 0x5eed_u64;
        let mut next = move || {
            seed = seed.wrapping_mul(6364136223846793005).wrapping_add(1442695040888963407);
            (seed >> 33) as usize
        };
        for _ in 0..2000 {
            let size = 1 + next() % 40;
            let old: Vec<String> = (0..size).map(|at| format!("!r{at}:x")).collect();
            let mut new: Vec<String> = old.iter().filter(|_| next() % 5 != 0).cloned().collect();
            for fresh in 0..next() % 4 {
                let at = if new.is_empty() { 0 } else { next() % (new.len() + 1) };
                new.insert(at, format!("!fresh{fresh}-{}:x", next() % 1000));
            }
            // A few moves, some of rooms that changed and some not.
            let mut changed = HashSet::new();
            for _ in 0..next() % 5 {
                if new.is_empty() {
                    break;
                }
                let from = next() % new.len();
                let room = new.remove(from);
                if next() % 2 == 0 {
                    changed.insert(room.clone());
                }
                let at = next() % (new.len() + 1);
                new.insert(at, room);
            }
            for room in &new {
                if next() % 7 == 0 {
                    changed.insert(room.clone());
                }
            }
            if let Some(delta) = delta(&old, &new, &changed) {
                assert_eq!(apply(&old, &delta), new, "old {old:?} new {new:?} dirty {changed:?}");
                let mut held = old.clone();
                apply_in_place(&mut held, &delta);
                assert_eq!(held, new);
                // Every changed or new room in the new list is carried.
                let carried: HashSet<&str> = delta.changed.iter().map(|(_, id)| id.as_str()).collect();
                for room in &new {
                    if changed.contains(room) || !old.contains(room) {
                        assert!(carried.contains(room.as_str()), "{room} not carried");
                    }
                }
            }
        }
    }
}
