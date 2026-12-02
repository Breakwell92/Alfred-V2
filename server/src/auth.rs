use axum::extract::{Request, State};
use axum::http::{HeaderMap, StatusCode, header};
use axum::middleware::Next;
use axum::response::{IntoResponse, Response};
use subtle::ConstantTimeEq;

use crate::AppState;

fn bearer(headers: &HeaderMap) -> Option<&[u8]> {
    let value = headers.get(header::AUTHORIZATION)?.to_str().ok()?;
    let (scheme, token) = value.split_once(' ')?;
    scheme
        .eq_ignore_ascii_case("bearer")
        .then_some(token.as_bytes())
}

/// Rejects any request without the correct bearer token: 401, empty body.
pub async fn require_token(State(state): State<AppState>, req: Request, next: Next) -> Response {
    let ok = !state.token.is_empty()
        && bearer(req.headers())
            .map(|got| got.ct_eq(state.token.as_bytes()).into())
            .unwrap_or(false);
    if ok {
        next.run(req).await
    } else {
        StatusCode::UNAUTHORIZED.into_response()
    }
}
