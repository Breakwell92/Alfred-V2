//! Fuzzy name matching shared by list and item lookups.

/// Lowercase, drop punctuation, collapse whitespace, strip one trailing "list"/"lists" word.
pub fn normalise(s: &str) -> String {
    let cleaned: String = s
        .chars()
        .filter_map(|c| {
            if c.is_alphanumeric() {
                Some(c.to_lowercase().collect::<String>())
            } else if c.is_whitespace() {
                Some(" ".to_string())
            } else {
                None
            }
        })
        .collect();
    let mut words: Vec<&str> = cleaned.split_whitespace().collect();
    if matches!(words.last(), Some(&"list") | Some(&"lists")) {
        words.pop();
    }
    words.join(" ")
}

/// Matching/uniqueness key: the normalised form, or trimmed lowercase if that is empty
/// (so a list literally named "List" is still findable).
pub fn key(s: &str) -> String {
    let n = normalise(s);
    if n.is_empty() {
        s.trim().to_lowercase()
    } else {
        n
    }
}

#[derive(Debug, PartialEq)]
pub enum Match<T> {
    One(T),
    None,
    Ambiguous(Vec<T>),
}

fn pick<T>(mut hits: Vec<T>) -> Option<Match<T>> {
    match hits.len() {
        0 => None,
        1 => Some(Match::One(hits.remove(0))),
        _ => Some(Match::Ambiguous(hits)),
    }
}

/// True when every word of `part` appears as a whole word in `whole`.
fn words_within(part: &str, whole: &str) -> bool {
    let whole: Vec<&str> = whole.split(' ').collect();
    part.split(' ').all(|w| whole.contains(&w))
}

/// Steps in order: exact normalised match, whole-word containment either way,
/// Levenshtein <= 2 (both sides at least 5 chars).
/// More than one hit at the first step that hits is `Ambiguous`.
pub fn find<'a, T>(query: &str, candidates: &'a [T], name: impl Fn(&T) -> &str) -> Match<&'a T> {
    find_in(query, &[candidates], name)
}

/// Like `find`, over several pools in priority order: each step is tried against
/// every pool (first pool first) before moving to the next, looser step. So an exact
/// match in a later pool beats a containment match in an earlier one.
pub fn find_in<'a, T>(query: &str, pools: &[&'a [T]], name: impl Fn(&T) -> &str) -> Match<&'a T> {
    let q = key(query);
    if q.is_empty() {
        return Match::None;
    }
    let normed: Vec<Vec<(&T, String)>> = pools
        .iter()
        .map(|pool| {
            pool.iter()
                .map(|c| (c, key(name(c))))
                .filter(|(_, n)| !n.is_empty())
                .collect()
        })
        .collect();

    let steps: [&dyn Fn(&str) -> bool; 3] = [
        &|n| n == q,
        &|n| words_within(&q, n) || words_within(n, &q),
        &|n| n.chars().count() >= 5 && q.chars().count() >= 5 && strsim::levenshtein(n, &q) <= 2,
    ];
    for step in steps {
        for pool in &normed {
            let hits: Vec<&T> = pool
                .iter()
                .filter(|(_, n)| step(n))
                .map(|(c, _)| *c)
                .collect();
            if let Some(m) = pick(hits) {
                return m;
            }
        }
    }
    Match::None
}

#[cfg(test)]
mod tests {
    use super::*;

    fn s(v: &[&'static str]) -> Vec<&'static str> {
        v.to_vec()
    }

    #[test]
    fn normalise_strips_punctuation_and_list() {
        assert_eq!(normalise("  Shopping List! "), "shopping");
    }

    #[test]
    fn exact_match() {
        let c = s(&["Shopping list", "To-do"]);
        assert_eq!(find("shopping", &c, |x| x), Match::One(&"Shopping list"));
    }

    #[test]
    fn typo_within_distance_two() {
        let c = s(&["Shopping list", "To-do"]);
        assert_eq!(find("shoping", &c, |x| x), Match::One(&"Shopping list"));
    }

    #[test]
    fn containment_ambiguous() {
        let c = s(&["Milk shake list", "Oat milk"]);
        assert_eq!(
            find("milk", &c, |x| x),
            Match::Ambiguous(vec![&"Milk shake list", &"Oat milk"])
        );
    }

    #[test]
    fn empty_queries_match_nothing() {
        let c = s(&["Shopping list", "To-do"]);
        assert_eq!(find("", &c, |x| x), Match::None);
        assert_eq!(find("list", &c, |x| x), Match::None);
    }

    #[test]
    fn todo_matches_to_dash_do() {
        assert_eq!(normalise("To-do"), "todo");
        assert_eq!(normalise("Dan's"), "dans");
        let c = s(&["To-do"]);
        assert_eq!(find("todo", &c, |x| x), Match::One(&"To-do"));
    }

    #[test]
    fn list_of_films_keeps_leading_list() {
        assert_eq!(normalise("List of films"), "list of films");
    }

    #[test]
    fn list_named_list_is_findable() {
        let c = s(&["List", "To-do"]);
        assert_eq!(find("list", &c, |x| x), Match::One(&"List"));
    }

    #[test]
    fn short_words_do_not_fuzzy_match() {
        let c = s(&["figs"]);
        assert_eq!(find("eggs", &c, |x| x), Match::None);
    }

    #[test]
    fn ham_does_not_match_shampoo() {
        let c = s(&["shampoo"]);
        assert_eq!(find("ham", &c, |x| x), Match::None);
    }

    #[test]
    fn steak_does_not_match_tea() {
        let c = s(&["tea"]);
        assert_eq!(find("steak", &c, |x| x), Match::None);
    }

    #[test]
    fn whole_word_containment_matches() {
        let c = s(&["oat milk", "shampoo"]);
        assert_eq!(find("milk", &c, |x| x), Match::One(&"oat milk"));
        let l = s(&["Weekly shopping list", "To-do"]);
        assert_eq!(
            find("shopping", &l, |x| x),
            Match::One(&"Weekly shopping list")
        );
    }

    #[test]
    fn exact_in_later_pool_beats_containment_in_earlier_pool() {
        let open = s(&["milk chocolate"]);
        let done = s(&["milk"]);
        assert_eq!(find_in("milk", &[&open, &done], |x| x), Match::One(&"milk"));
    }

    #[test]
    fn exact_in_both_pools_prefers_first() {
        let open = s(&["milk"]);
        let done = s(&["Milk"]);
        assert_eq!(find_in("milk", &[&open, &done], |x| x), Match::One(&"milk"));
    }

    #[test]
    fn no_match() {
        let c = s(&["Shopping list", "To-do"]);
        assert_eq!(find("garden", &c, |x| x), Match::None);
    }
}
