//! Fuzzy name matching shared by list and item lookups.

/// Lowercase, strip punctuation, drop the filler word "list(s)", collapse whitespace.
pub fn normalise(s: &str) -> String {
    let cleaned: String = s
        .chars()
        .map(|c| {
            if c.is_alphanumeric() {
                c.to_lowercase().collect::<String>()
            } else {
                " ".to_string()
            }
        })
        .collect();
    cleaned
        .split_whitespace()
        .filter(|w| *w != "list" && *w != "lists")
        .collect::<Vec<_>>()
        .join(" ")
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

/// Steps in order: exact normalised match, containment either way, Levenshtein <= 2.
/// More than one hit at the first step that hits is `Ambiguous`.
pub fn find<'a, T>(query: &str, candidates: &'a [T], name: impl Fn(&T) -> &str) -> Match<&'a T> {
    let q = normalise(query);
    if q.is_empty() {
        return Match::None;
    }
    let normed: Vec<(&T, String)> = candidates
        .iter()
        .map(|c| (c, normalise(name(c))))
        .filter(|(_, n)| !n.is_empty())
        .collect();

    let steps: [&dyn Fn(&str) -> bool; 3] = [
        &|n| n == q,
        &|n| n.contains(q.as_str()) || q.contains(n),
        &|n| strsim::levenshtein(n, &q) <= 2,
    ];
    for step in steps {
        let hits: Vec<&T> = normed
            .iter()
            .filter(|(_, n)| step(n))
            .map(|(c, _)| *c)
            .collect();
        if let Some(m) = pick(hits) {
            return m;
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
    fn no_match() {
        let c = s(&["Shopping list", "To-do"]);
        assert_eq!(find("garden", &c, |x| x), Match::None);
    }
}
