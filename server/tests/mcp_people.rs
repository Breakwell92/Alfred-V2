mod common;

use common::Client;
use serde_json::json;

#[tokio::test]
async fn add_person_reply_and_exists() {
    let mut c = Client::connect().await;
    assert_eq!(
        c.ok("list_people", json!({})).await,
        "You haven't told me about anyone yet."
    );
    assert_eq!(
        c.ok(
            "add_person",
            json!({"name": "Kate", "relationship": "sister", "birthday": "03-14"})
        )
        .await,
        "Added Kate, your sister, birthday 14 March."
    );
    assert_eq!(
        c.ok("add_person", json!({"name": "kate"})).await,
        "You already have Kate."
    );
    assert_eq!(
        c.ok(
            "add_person",
            json!({"name": "Sam", "birthday": "1990-07-02"})
        )
        .await,
        "Added Sam, birthday 2 July 1990."
    );
    assert_eq!(c.ok("add_person", json!({"name": "Bo"})).await, "Added Bo.");
    assert_eq!(
        c.ok("list_people", json!({})).await,
        "Kate (sister), Sam, Bo"
    );
}

#[tokio::test]
async fn add_person_rejects_bad_input() {
    let mut c = Client::connect().await;
    let (text, err) = c.call("add_person", json!({"name": "  "})).await;
    assert!(err);
    assert_eq!(text, "A person needs a name.");
    let (text, err) = c
        .call("add_person", json!({"name": "Kate", "birthday": "13-40"}))
        .await;
    assert!(err, "{text}");
    let (_, err) = c.call("find_person", json!({"person": "Nobody"})).await;
    assert!(err);
}

#[tokio::test]
async fn my_mum_matches_relationship() {
    let mut c = Client::connect().await;
    c.ok("add_person", json!({"name": "Jean", "relationship": "mum"}))
        .await;
    c.ok(
        "add_person",
        json!({"name": "Kate", "relationship": "sister"}),
    )
    .await;
    let text = c.ok("find_person", json!({"person": "my mum"})).await;
    assert!(text.starts_with("Jean, your mum."), "{text}");
    let text = c.ok("find_person", json!({"person": "My Sister"})).await;
    assert!(text.starts_with("Kate, your sister."), "{text}");
}

#[tokio::test]
async fn my_mum_ambiguous_lists_candidates() {
    let mut c = Client::connect().await;
    c.ok("add_person", json!({"name": "Jean", "relationship": "mum"}))
        .await;
    c.ok("add_person", json!({"name": "Pat", "relationship": "mum"}))
        .await;
    let (text, err) = c.call("find_person", json!({"person": "my mum"})).await;
    assert!(err);
    assert_eq!(text, "Did you mean: Jean, Pat?");
}

#[tokio::test]
async fn nickname_matches() {
    let mut c = Client::connect().await;
    c.ok(
        "add_person",
        json!({"name": "Katherine Brown", "nicknames": ["Kit", "Katie"], "notes": "Likes pottery"}),
    )
    .await;
    let text = c.ok("find_person", json!({"person": "katie"})).await;
    assert_eq!(
        text,
        "Katherine Brown. Also called Kit, Katie. Notes: Likes pottery. No gift ideas yet."
    );
}

#[tokio::test]
async fn update_person_empty_string_clears_birthday() {
    let mut c = Client::connect().await;
    c.ok(
        "add_person",
        json!({"name": "Kate", "relationship": "sister", "birthday": "03-14", "notes": "hi"}),
    )
    .await;
    assert_eq!(
        c.ok("update_person", json!({"person": "Kate", "birthday": ""}))
            .await,
        "Updated Kate."
    );
    let text = c.ok("find_person", json!({"person": "Kate"})).await;
    assert!(!text.contains("irthday"), "{text}");
    assert!(text.contains("Notes: hi"), "{text}");

    // Clearing relationship and renaming; nicknames are replaced.
    c.ok(
        "update_person",
        json!({"person": "Kate", "name": "Katie", "relationship": "", "nicknames": ["K"]}),
    )
    .await;
    let text = c.ok("find_person", json!({"person": "K"})).await;
    assert_eq!(text, "Katie. Also called K. Notes: hi. No gift ideas yet.");

    let (text, err) = c
        .call("update_person", json!({"person": "Katie", "name": ""}))
        .await;
    assert!(err);
    assert_eq!(text, "A person needs a name.");
    let (_, err) = c
        .call(
            "update_person",
            json!({"person": "Katie", "birthday": "13-40"}),
        )
        .await;
    assert!(err);
}

#[tokio::test]
async fn update_person_name_clash_is_an_error() {
    let mut c = Client::connect().await;
    c.ok("add_person", json!({"name": "Kate"})).await;
    c.ok("add_person", json!({"name": "Sam"})).await;
    let (text, err) = c
        .call("update_person", json!({"person": "Sam", "name": "kate"}))
        .await;
    assert!(err);
    assert_eq!(text, "You already have Kate.");
}

#[tokio::test]
async fn gift_idea_add_list_mark_bought() {
    let mut c = Client::connect().await;
    c.ok("add_person", json!({"name": "Kate"})).await;
    assert_eq!(
        c.ok("list_gift_ideas", json!({"person": "Kate"})).await,
        "No gift ideas for Kate yet."
    );
    assert_eq!(
        c.ok(
            "add_gift_idea",
            json!({"person": "Kate", "idea": "a pottery class"})
        )
        .await,
        "Saved a gift idea for Kate: a pottery class."
    );
    c.ok(
        "add_gift_idea",
        json!({"person": "Kate", "idea": "a scarf", "notes": "blue"}),
    )
    .await;
    assert_eq!(
        c.ok("list_gift_ideas", json!({"person": "Kate"})).await,
        "Gift ideas for Kate: 1. a pottery class, 2. a scarf"
    );
    let text = c.ok("find_person", json!({"person": "Kate"})).await;
    assert!(text.ends_with("2 gift ideas not bought yet."), "{text}");

    assert_eq!(
        c.ok(
            "mark_gift_bought",
            json!({"person": "Kate", "idea": "pottery class"})
        )
        .await,
        "Marked the pottery class as bought."
    );
    assert_eq!(
        c.ok("list_gift_ideas", json!({"person": "Kate"})).await,
        "Gift ideas for Kate: 1. a scarf"
    );
    assert_eq!(
        c.ok(
            "list_gift_ideas",
            json!({"person": "Kate", "include_bought": true})
        )
        .await,
        "Gift ideas for Kate: 1. a scarf. Bought: a pottery class."
    );
    // By number, among the unbought.
    assert_eq!(
        c.ok("mark_gift_bought", json!({"person": "Kate", "idea": "1"}))
            .await,
        "Marked the scarf as bought."
    );
    let (text, err) = c
        .call("mark_gift_bought", json!({"person": "Kate", "idea": "1"}))
        .await;
    assert!(err, "{text}");
    let (text, err) = c
        .call(
            "mark_gift_bought",
            json!({"person": "Kate", "idea": "a boat"}),
        )
        .await;
    assert!(err);
    assert_eq!(text, "I can't find a boat in Kate's gift ideas.");
    let (_, err) = c
        .call("add_gift_idea", json!({"person": "Kate", "idea": " "}))
        .await;
    assert!(err);
}

#[tokio::test]
async fn schemas_have_no_forbidden_keywords() {
    let mut c = Client::connect().await;
    let reply = c.rpc("tools/list", json!({})).await;
    let tools = reply["result"]["tools"].as_array().unwrap();
    let names: Vec<&str> = tools.iter().map(|t| t["name"].as_str().unwrap()).collect();
    for expected in [
        "add_person",
        "update_person",
        "find_person",
        "list_people",
        "add_gift_idea",
        "list_gift_ideas",
        "mark_gift_bought",
    ] {
        assert!(names.contains(&expected), "missing {expected}");
    }
    for tool in tools {
        let schema = tool["inputSchema"].to_string();
        for bad in ["minimum", "maximum", "multipleOf", "minLength", "maxLength"] {
            assert!(
                !schema.contains(bad),
                "{} has {bad}: {schema}",
                tool["name"]
            );
        }
        let required: Vec<&str> = tool["inputSchema"]["required"]
            .as_array()
            .map(|r| r.iter().map(|v| v.as_str().unwrap()).collect())
            .unwrap_or_default();
        for optional in [
            "relationship",
            "nicknames",
            "birthday",
            "notes",
            "include_bought",
        ] {
            assert!(
                !required.contains(&optional),
                "{} requires {optional}",
                tool["name"]
            );
        }
        if tool["name"] == "update_person" {
            assert!(!required.contains(&"name"), "update_person requires name");
        }
    }
}
