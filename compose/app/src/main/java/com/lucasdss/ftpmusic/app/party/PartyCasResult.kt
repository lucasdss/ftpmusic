package com.lucasdss.ftpmusic.app.party

sealed class PartyCasResult {
    data class Ok(val session: PartySessionDocument) : PartyCasResult()
    data class Conflict(val session: PartySessionDocument) : PartyCasResult()
    data class Err(val message: String) : PartyCasResult()
}
