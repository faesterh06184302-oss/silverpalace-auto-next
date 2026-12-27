package io.github.silverpalace.auto.core.flow

import io.github.silverpalace.auto.core.model.CharacterRules
import io.github.silverpalace.auto.core.model.GameState
import io.github.silverpalace.auto.core.model.LayoutNotCalibratedException
import io.github.silverpalace.auto.core.model.LayoutProfile
import io.github.silverpalace.auto.core.model.OcrLine
import io.github.silverpalace.auto.core.model.Point
import io.github.silverpalace.auto.core.text.TraditionalToSimplified
import kotlin.math.abs

/**
 * Outer campaign menu state machine ported from upstream `campaign.py`.
 */
class CampaignEngine(
    private val layout: LayoutProfile,
    private val ocr: ScreenOcrPort,
    private val pilot: PilotEngine,
    private val input: InputPort,
    private val store: StateStorePort,
    private val stopSignal: StopSignal,
    private val clock: ClockAndSleep,
    private val logger: RunLogger,
    private val config: RunConfig = RunConfig(),
) {
    var moves: Int = 0
        private set

    private fun compactText(lines: List<OcrLine>): String =
        lines.joinToString("|") { TraditionalToSimplified.normalize(it.text).replace(" ", "") }

    private fun findButton(lines: List<OcrLine>, name: String): OcrLine? =
        lines.firstOrNull { TraditionalToSimplified.normalize(it.text).replace(" ", "") == name }

    private fun click(point: Point, waitUnits: Int = 4) {
        if (stopSignal.isStopRequested()) throw StopRequestedException()
        input.tap(point.x, point.y)
        moves++
        clock.sleepMs((waitUnits * 550L))
    }

    fun stamina(lines: List<OcrLine>): Int? {
        val minX = layout.requireValue(layout.staminaMinX, "staminaMinX")
        val maxY = layout.requireValue(layout.staminaMaxY, "staminaMaxY")
        for (item in lines) {
            if (item.cx < minX || item.cy > maxY) continue
            val match = STAMINA_REGEX.find(item.text.replace(" ", "")) ?: continue
            val value = match.groupValues[1].toInt()
            if (value <= 300) return value
        }
        return null
    }

    fun rewardCount(lines: List<OcrLine>): Pair<Int, Int>? {
        val rect = layout.rewardCountRect ?: return null
        fun parse(candidates: List<OcrLine>): Pair<Int, Int>? {
            for (item in candidates) {
                val match = REWARD_COUNT_REGEX.matchEntire(item.text.replace(" ", "")) ?: continue
                val cur = match.groupValues[1].toIntOrNull() ?: continue
                val max = match.groupValues[2].toIntOrNull() ?: continue
                if (max in 1..40 && cur in 0..max) return cur to max
            }
            return null
        }
        val inRect = lines.filter {
            it.cx in rect.left..rect.right && it.cy in rect.top..rect.bottom
        }
        return parse(inRect) ?: parse(ocr.readRegion(rect, upscale = 2))
    }

    fun rewardUnitCost(lines: List<OcrLine>, rewardBtn: OcrLine, curCount: Int): Int {
        if (curCount <= 0) return 5
        val nearby = lines.filter {
            abs(it.cx - rewardBtn.cx) <= 220 && it.cy in (rewardBtn.cy - 130)..(rewardBtn.cy - 20)
        }
        val costMatches = nearby.mapNotNull { line ->
            val compact = line.text.replace(" ", "")
            REWARD_COST_REGEX.find(compact)?.groupValues?.get(1)?.toIntOrNull()
        }
        val fallbackMatches = if (costMatches.isEmpty()) {
            nearby.mapNotNull { line ->
                STANDALONE_INT_REGEX.matchEntire(line.text.replace(" ", ""))?.groupValues?.get(1)?.toIntOrNull()
            }
        } else {
            emptyList()
        }
        for (total in costMatches + fallbackMatches) {
            if (total > 0 && total % curCount == 0 && (total / curCount) in 1..30) {
                return total / curCount
            }
        }
        return 5
    }

    fun newRun(): GameState {
        val old = store.load()
        val rules = store.loadCharacterRules()
        var st = GameState(
            maxDisc = old.maxDisc,
            maxPlays = old.maxPlays,
            slots = old.slots,
            targets = old.targets,
            noFace = rules?.noFace ?: false,
            moonFeather = rules?.moonFeather ?: false,
        )
        if (st.moonFeather) {
            st = st.copy(preferFlush = config.kuratiFlush)
        }
        store.save(st)
        return st
    }

    fun run() {
        var losses = 0
        var errors = 0
        var lastOutcome: String? = null
        var stuck = 0
        var mark = -1
        var seenActions = -1
        var movedAt = clock.nowMs()
        var triedRefillOrReward = false
        var rewardAdjustAttempts = 0
        logger.log("自动推关开始")

        while (true) {
            if (stopSignal.isStopRequested()) {
                logger.log("停止信号触发")
                return
            }
            val totalActions = moves + pilot.clicks
            if (totalActions != mark) {
                mark = totalActions
                movedAt = clock.nowMs()
            }
            try {
                val lines = ocr.readFullScreen()
                val text = compactText(lines)

                if (REFILL_KEYWORDS.any { it in text } || (triedRefillOrReward && "购买" in text)) {
                    val cancel = findButton(lines, "取消") ?: run {
                        logger.log("STOP 未识别取消，不购买")
                        return
                    }
                    triedRefillOrReward = true
                    click(Point(cancel.cx, cancel.cy), 2)
                    if ("行程不足" in text) {
                        logger.log("每日行程已耗尽，停止")
                        return
                    }
                    logger.log("取消补充，不购买")
                    continue
                }
                if ("红藤尽头" in text && findButton(lines, "结算") != null) {
                    logger.log("通关，点结算")
                    lastOutcome = "win"
                    losses = 0
                    click(layout.requirePoint(layout.menuSettleButton, "menuSettleButton"), 5)
                    continue
                }
                if ((DISMISS_OVERLAY_REGEX.containsMatchIn(text) ||
                        ("恭喜获得" in text &&
                            findButton(lines, "领取奖励") == null &&
                            findButton(lines, "取消") == null &&
                            findButton(lines, "退出") == null &&
                            findButton(lines, "跳过") == null)) &&
                    "回合" !in text &&
                    "桌边服务" !in text
                ) {
                    if ("竞秘失败" in text) {
                        lastOutcome = "loss"
                    } else if ("竞秘成功" in text) {
                        lastOutcome = "win"
                        losses = 0
                    }
                    click(layout.requirePoint(layout.menuContinuePoint, "menuContinuePoint"), 3)
                    continue
                }
                if ("领取奖励" in text) {
                    val reward = findButton(lines, "领取奖励")
                    val retry = findButton(lines, "重新挑战")
                    val skip = findButton(lines, "跳过") ?: findButton(lines, "跳过并退出")
                    if (reward == null || (retry == null && skip == null)) {
                        logger.log("STOP 结算按钮未确认")
                        return
                    }
                    val won = "竞秘成功" in text || (lastOutcome == "win" && "失败" !in text)
                    val lost = !won && ("失败" in text || (retry != null && skip == null))
                    if (won) {
                        lastOutcome = "win"
                        losses = 0
                    } else if (lost) {
                        lastOutcome = "loss"
                    }
                    val energy = stamina(lines)
                    if (energy != null && energy <= 0) {
                        logger.log("每日行程已耗尽（0/300），停止")
                        return
                    }
                    if (config.claimRewards && !triedRefillOrReward) {
                        val countPair = rewardCount(lines)
                        if (countPair != null) {
                            val unitCost = rewardUnitCost(lines, reward, countPair.first)
                            val target = if (energy != null) minOf(countPair.second, energy / unitCost) else countPair.second
                            if (target <= 0) {
                                triedRefillOrReward = true
                                logger.log("行程不足（$energy/300），跳过领奖")
                            } else if (countPair.first != target &&
                                rewardAdjustAttempts < 2 &&
                                layout.rewardPlusButton != null &&
                                layout.rewardMinusButton != null
                            ) {
                                val btn = if (countPair.first < target) layout.rewardPlusButton else layout.rewardMinusButton
                                val delta = abs(target - countPair.first).coerceAtMost(countPair.second)
                                rewardAdjustAttempts++
                                logger.log("调整领奖倍率 ${countPair.first}/${countPair.second} -> $target/${countPair.second}（行程 $energy）")
                                repeat(delta) {
                                    if (stopSignal.isStopRequested()) throw StopRequestedException()
                                    input.tap(btn.x, btn.y)
                                    moves++
                                    clock.sleepMs(220L)
                                }
                                clock.sleepMs(500L)
                                continue
                            } else if (energy == null || countPair.first * unitCost <= energy) {
                                triedRefillOrReward = true
                                logger.log("尝试领取奖励 ${countPair.first}/${countPair.second}，行程 $energy")
                                click(Point(reward.cx, reward.cy), 5)
                                continue
                            } else {
                                triedRefillOrReward = true
                                logger.log("倍率未对齐且行程不足（${countPair.first}/${countPair.second}，行程 $energy），跳过领奖")
                            }
                        } else if (energy == null || energy >= 5) {
                            triedRefillOrReward = true
                            logger.log("尝试领取奖励，行程 $energy")
                            click(Point(reward.cx, reward.cy), 5)
                            continue
                        }
                    }
                    if (config.oneRun && lost) {
                        logger.log("单局结束，失败")
                        return
                    }
                    if (lost) {
                        losses++
                        if (losses >= 5) {
                            logger.log("STOP 连续失败 $losses")
                            return
                        }
                        if (retry == null) {
                            logger.log("STOP 未识别重新挑战")
                            return
                        }
                        newRun()
                        triedRefillOrReward = false
                        rewardAdjustAttempts = 0
                        logger.log("失败，重新挑战")
                        click(Point(retry.cx, retry.cy), 5)
                        continue
                    }
                    if (skip == null) {
                        logger.log("STOP 未识别跳过，保留结算页")
                        return
                    }
                    rewardAdjustAttempts = 0
                    logger.log("跳过领奖")
                    click(Point(skip.cx, skip.cy), 4)
                    if (config.oneRun) {
                        logger.log("单局结束")
                        return
                    }
                    continue
                }
                val retryBtn = findButton(lines, "重新挑战")
                val exitBtn = findButton(lines, "退出")
                if (exitBtn != null && (retryBtn != null || "竞秘成功" in text || "竞秘失败" in text || "无可领取" in text)) {
                    if (config.oneRun) {
                        logger.log("单局结束")
                        return
                    }
                    val isLoss = lastOutcome == "loss" || ("失败" in text && lastOutcome != "win")
                    triedRefillOrReward = false
                    rewardAdjustAttempts = 0
                    if (isLoss && retryBtn != null) {
                        losses++
                        if (losses >= 5) {
                            logger.log("STOP 连续失败 $losses")
                            return
                        }
                        newRun()
                        logger.log("失败，点 ${retryBtn.text}")
                        click(Point(retryBtn.cx, retryBtn.cy), 5)
                    } else {
                        logger.log("点 ${exitBtn.text}")
                        click(Point(exitBtn.cx, exitBtn.cy), 5)
                    }
                    continue
                }
                if ("开始竞秘" in text) {
                    triedRefillOrReward = false
                    rewardAdjustAttempts = 0
                    lastOutcome = null
                    newRun()
                    logger.log("开新局 ${DIFFICULTY_REGEX.find(text)?.value.orEmpty()}".trim())
                    click(layout.requirePoint(layout.menuStartButton, "menuStartButton"), 6)
                    continue
                }
                if (findButton(lines, "挑战") != null) {
                    triedRefillOrReward = false
                    rewardAdjustAttempts = 0
                    if (isCharacterCleared(text)) {
                        if (config.oneCharacter) {
                            logger.log("角色全通，停止")
                            return
                        }
                        val rightArrow = layout.requirePoint(layout.menuRightArrow, "menuRightArrow")
                        var advanced = false
                        for (hop in 0 until 8) {
                            click(rightArrow, 3)
                            var lines2: List<OcrLine> = emptyList()
                            var text2 = ""
                            for (retry in 0 until 3) {
                                lines2 = ocr.readFullScreen()
                                text2 = compactText(lines2)
                                if (findButton(lines2, "挑战") != null || LOCKED_REGEX.containsMatchIn(text2)) break
                                clock.sleepMs(1500L)
                            }
                            if (LOCKED_REGEX.containsMatchIn(text2)) {
                                logger.log("STOP 下一个角色未解锁，全部角色已打完")
                                return
                            }
                            if (findButton(lines2, "挑战") != null && !isCharacterCleared(text2)) {
                                logger.log("角色全通，切到下一个角色")
                                advanced = true
                                break
                            }
                        }
                        if (!advanced) {
                            logger.log("STOP 全部已解锁角色已通关或切换失败")
                            return
                        }
                        continue
                    }
                    val rules = characterRules(text)
                    store.saveCharacterRules(rules)
                    if (rules.moonFeather) {
                        logger.log("识别到库拉蒂，启用月亮羽毛牌组")
                    }
                    logger.log("点挑战")
                    click(layout.requirePoint(layout.menuChallengeButton, "menuChallengeButton"), 5)
                    continue
                }

                val before = moves + pilot.clicks
                if (before != seenActions) stuck = 0
                pilot.runUntilMenu()
                errors = 0
                seenActions = moves + pilot.clicks
                stuck = if (seenActions == before) stuck + 1 else 0
                if (stuck >= 5 && clock.nowMs() - movedAt > 90_000L) {
                    logger.log("STOP 页面一直没有进展，最后：${pilot.lastLog.take(120)}")
                    return
                }
            } catch (e: LayoutNotCalibratedException) {
                throw e
            } catch (e: StopRequestedException) {
                logger.log("停止信号触发")
                return
            } catch (e: PilotAbortException) {
                errors++
                logger.log("出错，重试 $errors ${e.message}")
                if (errors >= 6) {
                    logger.log("STOP ${e.message}")
                    return
                }
                clock.sleepMs(2000L)
            } catch (e: Exception) {
                errors++
                logger.log("异常，重试 $errors ${e::class.simpleName}: ${e.message}")
                if (errors >= 6) {
                    logger.log("STOP 异常过多")
                    return
                }
                clock.sleepMs(2000L)
            }
        }
    }

    companion object {
        private val REFILL_KEYWORDS = listOf("补充", "行程不足", "购买铁币", "铁币不足")
        private val STAMINA_REGEX = Regex("(?<!\\d)(\\d{1,3})[/／]300(?!\\d)")
        private val CLEARED_ALL_REGEX = Regex("已通[^0-9]{0,3}(\\d+)[/／](\\d+)")
        private val DISMISS_OVERLAY_REGEX = Regex("(?:点击|点选|轻触|轻点)(?:空白处|任意处|任意位置|屏幕|画面)(?:继续|关闭)")
        private val DIFFICULTY_REGEX = Regex("难度[IVX\\d]{1,4}")
        private val REWARD_COUNT_REGEX = Regex("^(\\d{1,2})[/／](\\d{1,2})$")
        private val REWARD_COST_REGEX = Regex("消耗\\D{0,4}(\\d{1,3})")
        private val STANDALONE_INT_REGEX = Regex("^(\\d{1,3})$")
        private val LOCKED_REGEX = Regex("未解锁|解锁条件")

        fun isCharacterCleared(text: String): Boolean {
            val norm = TraditionalToSimplified.normalize(text)
            val match = CLEARED_ALL_REGEX.find(norm) ?: return false
            val cleared = match.groupValues[1].toIntOrNull() ?: return false
            val total = match.groupValues[2].toIntOrNull() ?: return false
            return total > 0 && cleared >= total
        }

        fun characterRules(text: String): CharacterRules {
            val norm = TraditionalToSimplified.normalize(text)
            return CharacterRules(
                noFace = "没有人物" in norm,
                moonFeather = "库拉蒂" in norm || ("26张月亮" in norm && "26张羽毛" in norm),
            )
        }
    }
}
