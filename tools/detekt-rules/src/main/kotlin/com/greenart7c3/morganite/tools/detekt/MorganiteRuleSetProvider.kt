package com.greenart7c3.morganite.tools.detekt

import dev.detekt.api.RuleName
import dev.detekt.api.RuleSet
import dev.detekt.api.RuleSetId
import dev.detekt.api.RuleSetProvider

@Suppress("unused")
class MorganiteRuleSetProvider : RuleSetProvider {
    override val ruleSetId = RuleSetId("morganite")

    override fun instance() = RuleSet(ruleSetId, mapOf(RuleName("NoComments") to ::NoComments))
}
