package com.rimermike.virus.core

enum class ActionRisk { SAFE, REQUIRES_CONFIRMATION, DESTRUCTIVE }

/** Central gate for future tools. Destructive operations require explicit confirmation. */
object SafetyPolicy {
    fun isAllowed(risk: ActionRisk, explicitlyConfirmed: Boolean): Boolean =
        when (risk) {
            ActionRisk.SAFE -> true
            ActionRisk.REQUIRES_CONFIRMATION, ActionRisk.DESTRUCTIVE -> explicitlyConfirmed
        }
}
