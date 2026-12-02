package co.dbdigital.alfred.remote

/** Whether Alfred's own server and its list tools can be used right now. */
enum class RemoteStatus {
    /** No server URL or token in Settings. */
    NotConfigured,

    /** The last tool list arrived. */
    Ok,

    /** The server didn't answer in time, failed, or rejected the token. */
    Unavailable,
}
