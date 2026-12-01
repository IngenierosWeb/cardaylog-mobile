package com.ingenierosweb.jumper.application

data class AccountLinkState(val code: String = "", val reviewEmail: String = "",
    val message: String = "", val busy: Boolean = false, val intervalSeconds: Int = 5)
