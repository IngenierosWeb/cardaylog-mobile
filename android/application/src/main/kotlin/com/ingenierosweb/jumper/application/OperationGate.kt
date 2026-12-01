package com.ingenierosweb.jumper.application

/** Each operation owns its slot until its caller releases it in finally. */
class OperationGate {
    private val active = mutableSetOf<AppOperation>()
    val busy: Set<AppOperation> get() = synchronized(active) { active.toSet() }
    fun tryBegin(op: AppOperation): Boolean = synchronized(active) { active.add(op) }
    fun finish(op: AppOperation) { synchronized(active) { active.remove(op) } }
}
