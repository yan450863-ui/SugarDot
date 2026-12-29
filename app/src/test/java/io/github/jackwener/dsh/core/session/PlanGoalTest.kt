package io.github.jackwener.dsh.core.session

import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

class PlanGoalTest {
    private val plan = Mission("s", "生成 Debug APK 并验签", false, "space")
    private val answer = "## 计划步骤\n1. 检查依赖\n2. 构建\n## 验收条件\n- 生成 Debug APK\n- 验签\n## 限制\n- 不安装"
    private fun Mission.event(type: String, props: JsonObjectBuilder.() -> Unit = {}) =
        LoggedEvent(seq + 1, type, 1, buildJsonObject { put("turn", 7); props() })
    private fun Mission.started() = record(event("turn/start"))
    private fun Mission.finished(text: String = "") = record(event("turn/end") {
        putJsonObject("reason") { put("kind", "completed") }
    }, text)
    private fun Mission.proof(vararg ids: Int, token: String = ticket, issue: String = "", spent: Int = used) =
        record(event(TURN_OUTCOME) {
            putJsonObject("task") {
                put("ticket", token); put("used", spent); put("issue", issue)
                putJsonArray("checks") {
                    ids.forEach { i -> addJsonObject { put("index", i); put("tool", "linux_exec"); put("ordinal", i + 1) } }
                }
            }
        })
    private val choice get() = plan.started().finished(answer)
    private val goal get() = choice.transition(MissionAction.Goal)!!

    @Test fun abandonRevisionRetainsProofAndNeverAutoResumes() {
        val ready = plan.started().finished(answer)
        assertEquals(7, ready.proposalTurn)
        val original = ready.transition(MissionAction.Goal)!!.halt()
        val change = original.transition(MissionAction.Replan)!!.started().finished(answer)
        val kept = change.transition(MissionAction.DiscardRevision)!!
        assertEquals(MissionPhase.Paused, kept.phase)
        assertEquals(original.plan, kept.plan)
        assertEquals(original.confirmed, kept.confirmed)
        assertEquals(original.used, kept.used)
        assertFalse(kept.reviewing)
        assertFalse(kept.active)
        assertNotEquals(change.ticket, kept.ticket)
        assertNull(kept.transition(MissionAction.DiscardRevision))
        assertNull(ready.transition(MissionAction.DiscardRevision))
    }

    @Test fun exactCommands() {
        for (separator in listOf("\n", "\u3000", "  ", "\t")) {
            assertEquals("打包", taskIntent("/plan" + separator + "打包")!!.body)
            assertEquals(IntentKind.Goal, taskIntent("/GOAL" + separator + "打包")!!.kind)
        }
        assertEquals("", taskIntent("/goal")!!.body)
        assertEquals("", taskIntent("/plan  ")!!.body)
        assertEquals(IntentKind.Plan, taskIntent("先给我方案，先别动代码")!!.kind)
        assertEquals(IntentKind.Plan, taskIntent("先帮我制定计划")!!.kind)
    }
    @Test fun quotesAndOrdinaryMessagesAreInert() {
        for (s in listOf("/planner ab", "> /goal x", "`/goal foo`", "```\n/goal foo\n```", "/plan 怎么用？", "介绍 /goal", "可以", "改代码"))
            assertNull(s, taskIntent(s))
    }
    @Test fun menuChangesKeepContent() {
        assertEquals("/plan x\n\ny", taskDraft("/goal x\n\ny", IntentKind.Plan))
        assertEquals("x", taskDraft("/plan　x", null))
        assertEquals("/plan /planner foo", taskDraft("/planner foo", IntentKind.Plan))
    }
    @Test fun assistantCanOnlyPropose() {
        assertEquals(MissionPhase.Blocked, plan.started().finished("已经全部完成").phase)
        assertEquals(MissionPhase.Choice, choice.phase)
        assertEquals(0, choice.confirmed)
        assertEquals(listOf("不安装"), choice.plan.limits)
        assertEquals(2, choice.plan.checks.size)
        assertEquals(2, choice.plan.steps.size)
    }
    @Test fun executionsAreExclusive() {
        val once = choice.transition(MissionAction.Execute)!!
        assertFalse(once.goal); assertTrue(goal.goal)
        assertEquals(once.id, goal.id); assertEquals(once.plan, goal.plan)
        assertNull(once.transition(MissionAction.Goal))
        assertNull(once.transition(MissionAction.Execute))
        assertEquals(1, once.confirmed); assertEquals(1, goal.used)
        assertEquals("execute", once.mode)
        assertEquals("goal", goal.mode)
    }
    @Test fun changedPlanNeedsItsOwnChoice() {
        val revise = choice.transition(MissionAction.Revise, "不要安装")!!
        assertEquals(2, revise.revision)
        assertNull(revise.transition(MissionAction.Execute))
        val next = revise.started().finished(answer.replace("检查依赖", "检查环境"))
        assertEquals(choice.plan, next.previous)
        assertEquals("检查环境", next.plan.steps.first().text)
        assertNotEquals(choice.ticket, next.ticket)
    }
    @Test fun turnAndTickBoxesCannotProveSuccess() {
        val finished = goal.started().finished("- [x] 全部完成")
        assertEquals(MissionPhase.Blocked, finished.phase)
        assertEquals("unverified", finished.issue)
        assertEquals(0, finished.plan.checks.count { it.proof.isNotEmpty() })
    }
    @Test fun buildIsNotSignature() {
        val failed = goal.started().proof(0).finished()
        assertEquals(MissionPhase.Blocked, failed.phase)
        assertEquals("linux_exec · 7#1", failed.plan.checks.first().proof)
        val ok = failed.transition(MissionAction.Resume)!!.started().proof(1).finished()
        assertEquals(MissionPhase.Done, ok.phase)
        assertNull(ok.transition(MissionAction.Resume))
    }
    @Test fun duplicateStaleAndReplacedEventsCannotAdvance() {
        val task = goal.started()
        assertEquals(task, task.proof(0,1,token = "stale"))
        val e = task.event("tool/call") { put("callId", "a"); put("name","linux_exec") }
        val called = task.record(e)
        assertEquals(called, called.record(e))
        assertEquals(task, task.record(e.copy(data = JsonObject(e.data + (SURFACE_OP_KEY to JsonPrimitive("replace"))))))
        assertEquals(task, task.record(task.event("turn/end") { put("turn", 8) }))
    }
    @Test fun cancellationWinsOverLateEvidence() {
        val task = goal.started()
        val stopped = task.record(task.event("tool/call") { put("callId","id"); put("name","linux_exec") })
            .transition(MissionAction.Cancel)!!
        assertTrue(stopped.uncertain)
        val late = stopped.proof(0,1).finished()
        assertEquals(MissionPhase.Cancelled, late.phase)
        assertNull(late.transition(MissionAction.Resume))
    }
    @Test fun promotionKeepsJobAndBudget() {
        val running = choice.transition(MissionAction.Execute)!!.copy(jobs = listOf("job7"))
        val converted = running.transition(MissionAction.Promote)!!
        assertEquals(running.copy(goal = true), converted)
        val resumed = converted.halt().transition(MissionAction.Resume)!!
        assertEquals("verify", resumed.mode); assertEquals("job7", resumed.jobs.single())
    }
    @Test fun replanningDoesNotResetOrRelaxAcceptance() {
        val first = goal.started().proof(0, spent = 3).finished()
        val second = first.transition(MissionAction.Replan)!!.started().finished("## 步骤\n- 重试\n## 验收条件\n- 检查文件")
        assertEquals(first.plan.checks, second.plan.checks.take(2))
        assertTrue(second.reviewing)
        val keep = second.transition(MissionAction.Original)!!
        assertEquals(4, keep.used); assertEquals(first.plan, keep.plan); assertEquals(first.id, keep.id)
    }
    @Test fun budgetAndUsageAreDistinct() {
        val exhausted = goal.started().proof(spent = 6).finished()
        assertEquals(MissionPhase.Exhausted, exhausted.phase)
        assertNull(exhausted.transition(MissionAction.Resume))
        assertEquals(9, exhausted.transition(MissionAction.Raise)!!.limit)
        assertEquals(MissionPhase.Limited, goal.started().proof(issue = "quota").finished().phase)
    }
    @Test fun restartKeepsEvidenceWithoutAuthority() {
        val first = goal.started().proof(0, spent = 4)
        val restarted = Json.decodeFromString<Mission>(Json.encodeToString(first)).halt(reason = "interrupted")
        assertEquals(4, restarted.used); assertEquals(first.plan, restarted.plan)
        assertFalse(restarted.active)
        assertEquals("interrupted", restarted.issue)
        assertEquals("s", restarted.session)
    }
    @Test fun unknownSubmitRequiresReconciliation() {
        val result = goal.started().proof(issue = "unknown").finished()
        assertNull(result.transition(MissionAction.Resume))
        assertTrue(result.transition(MissionAction.Checked)!!.transition(MissionAction.Resume)!!.active)
    }
    @Test fun doNotCopyPrivateValuesToContract() {
        assertEquals("原文\n•••", taskSafe("原文\npassword=sample-fake"))
        assertEquals("•••",taskSafe("Bearer sample-fake"))
        assertFalse(goal.contract().containsKey("session"))
    }
    @Test fun userEvidenceIsExplicit() {
        val review = goal.started().proof(0).finished()
        assertEquals(MissionPhase.Done,review.transition(MissionAction.Confirm, "1")!!.phase)
        assertNull(review.transition(MissionAction.Confirm, "0"))
    }

    @Test fun failedEvidenceRevokesAnEarlierSuccess() {
        val first = goal.started().proof(0).finished()
        val second = first.transition(MissionAction.Resume)!!.started()
        val bad = second.record(second.event(TURN_OUTCOME) {
            putJsonObject("task") {
                put("ticket", second.ticket)
                putJsonArray("checks") { addJsonObject {
                    put("index", 0); put("tool", "linux_exec"); put("ordinal", 1); put("failed", true)
                } }
            }
        }).finished()
        assertTrue(bad.plan.checks.first().failed)
        assertEquals("linux_exec · 7#1", bad.plan.checks.first().failureRef)
        assertEquals("", bad.plan.checks.first().proof)
        assertFalse(bad.done)
    }

    @Test fun switchingAndClearingModeRetainsIndentedText() {
        assertEquals("更新说明", taskDraft("/plan　更新说明", null))
        assertEquals("/goal   /plan\n更新说明", taskDraft("  /plan\n更新说明", IntentKind.Goal))
    }

    @Test fun cancelledUnknownJobRequiresAcknowledgementButNeverResumes() {
        val cancelled = goal.copy(jobs = listOf("original")).transition(MissionAction.Cancel)!!
        val checked = cancelled.transition(MissionAction.Checked)!!
        assertTrue(checked.jobs.isEmpty())
        assertEquals(MissionPhase.Cancelled, checked.phase)
        assertNull(checked.transition(MissionAction.Resume))
    }

    @Test fun delayedLinuxStartAfterStopRetainsItsOriginalJob() {
        val start = goal.started()
        val linux = start.record(start.event("tool/call") { put("callId","job-call"); put("name","linux_exec") })
        val reading = linux.record(linux.event("tool/call") { put("callId","read-call"); put("name","read") })
        val paused = reading.halt()
        val result = paused.record(paused.event("tool/result") {
            putJsonObject("message") {
                put("toolCallId","job-call")
                putJsonArray("content") { addJsonObject {
                    put("type","text")
                    put("text","{\"job_id\":\"original\",\"status\":\"running\"}")
                } }
            }
        })
        assertEquals(listOf("original"), result.jobs)
        assertEquals(MissionPhase.Paused, result.phase)
        assertTrue(result.linuxCalls.isEmpty())
        assertEquals("verify", result.transition(MissionAction.Resume)!!.mode)
    }

    @Test fun numberedHeadingsAndTranslatedProposals() {
        for (text in listOf("## 一、计划步骤\n- A\n## 二、验收标准\n- B\n### 三、限制\n- C",
            "## Plan steps\n- A\n## Acceptance criteria\n- B\n## Constraints\n- C",
            "## Шаги плана\n- A\n## Критерии приемки\n- B\n## Ограничения\n- C")) {
            val p = plan.started().finished(text).plan
            assertEquals("A", p.steps.single().text)
            assertEquals("B", p.checks.single().text)
            assertEquals("C", p.limits.single())
        }
    }

    @Test fun newerArtifactInvalidatesOldSignatureWithoutSavingAPath() {
        val waiting = goal.started().proof(1).finished().transition(MissionAction.Resume)!!.started()
        val identity = "b".repeat(64)
        val rebuilt = waiting.record(waiting.event(TURN_OUTCOME) {
            putJsonObject("task") {
                put("ticket",waiting.ticket); put("apk",identity)
                putJsonArray("checks") {
                    addJsonObject { put("index",0); put("tool","linux_exec"); put("ordinal",1) }
                    addJsonObject { put("index",1); put("reset",true) }
                }
            }
        }).finished()
        assertEquals(MissionPhase.Blocked,rebuilt.phase)
        assertEquals("", rebuilt.plan.checks[1].proof)
        assertEquals(identity, rebuilt.transition(MissionAction.Resume)!!.contract().s("apk"))
    }

    @Test fun backgroundBuildKindTravelsOnlyWithAnOutstandingJob() {
        val running = goal.started()
        val waiting = running.record(running.event(TURN_OUTCOME) {
            putJsonObject("task") {
                put("ticket", running.ticket)
                putJsonArray("jobs") { add("original") }
                putJsonObject("jobKinds") { put("original","debug"); put("another","build") }
            }
        }).finished()
        val restored = Json.decodeFromString<Mission>(Json.encodeToString(waiting))
        assertEquals(mapOf("original" to "debug"), restored.jobKinds)
        val resumed = restored.transition(MissionAction.Resume)!!
        assertEquals("verify", resumed.mode)
        assertEquals("debug", resumed.contract().o("jobKinds")?.s("original"))
        assertTrue(restored.transition(MissionAction.Checked)!!.jobKinds.isEmpty())
    }

    @Test fun statusQuestionsDoNotRequestAnotherAttempt() {
        for (q in listOf("现在进度怎么样了？", "目前做到哪一步了", "目标进度", "看一下计划的进度", "What is the status?", "Статус"))
            assertTrue(q, taskStatusQuery(q))
        for (s in listOf("进度更新到文档", "完成了吗？没完成就改方案", "执行计划", ""))
            assertFalse(s, taskStatusQuery(s))
    }
}
