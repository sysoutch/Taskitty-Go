//! Shared, platform-neutral offline mutation protocol for Taskitty clients.
//! The Android UI currently owns persistence; this crate is the Rust contract
//! ready to be exposed to Kotlin through UniFFI once Android NDK packaging is added.
use serde::{Deserialize, Serialize};
use uuid::Uuid;

#[derive(Debug, Clone, Serialize, Deserialize, PartialEq)]
pub struct Mutation {
    pub id: Uuid,
    pub method: String,
    pub path: String,
    pub body: serde_json::Value,
    pub created_at_ms: i64,
    pub attempts: u32,
    pub last_error: Option<String>,
}

#[derive(Debug, Clone, Copy, PartialEq, Eq)]
pub enum ReplayDecision { Retry, StopForUser }

/// Network and 5xx failures can be retried. Auth, validation, and missing-resource
/// failures must halt the ordered queue because later mutations may depend on them.
pub fn decision_for_status(status: Option<u16>) -> ReplayDecision {
    match status { Some(400..=499) => ReplayDecision::StopForUser, _ => ReplayDecision::Retry }
}

#[cfg(test)] mod tests { use super::*;
    #[test] fn client_failures_stop_ordered_replay() { assert_eq!(decision_for_status(Some(401)), ReplayDecision::StopForUser); assert_eq!(decision_for_status(Some(404)), ReplayDecision::StopForUser); }
    #[test] fn transport_and_server_failures_retry() { assert_eq!(decision_for_status(None), ReplayDecision::Retry); assert_eq!(decision_for_status(Some(503)), ReplayDecision::Retry); }
}
