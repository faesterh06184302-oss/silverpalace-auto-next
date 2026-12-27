package io.github.silverpalace.auto.core.flow

import io.github.silverpalace.auto.core.engine.ClassicStrategy
import io.github.silverpalace.auto.core.engine.EsPlayEngine
import io.github.silverpalace.auto.core.engine.MarketPolicy
import io.github.silverpalace.auto.core.engine.ValueShop
import io.github.silverpalace.auto.core.model.GameState
import io.github.silverpalace.auto.core.model.HandLevel
import io.github.silverpalace.auto.core.model.HandType
import io.github.silverpalace.auto.core.model.Knower
import io.github.silverpalace.auto.core.model.KnowerListLayout
import io.github.silverpalace.auto.core.model.LayoutProfile
import io.github.silverpalace.auto.core.model.MoveKind
import io.github.silverpalace.auto.core.model.OcrLine
import io.github.silverpalace.auto.core.model.Point
import io.github.silverpalace.auto.core.model.RecognizedCard
import io.github.silverpalace.auto.core.model.Rect
import io.github.silverpalace.auto.core.model.ShopDecision
import io.github.silverpalace.auto.core.model.ShopItem
import io.github.silverpalace.auto.core.model.ShopSlotLayout
import io.github.silverpalace.auto.core.text.NameChecker
import io.github.silverpalace.auto.core.text.TargetGuard
import io.github.silverpalace.auto.core.text.TraditionalToSimplified
import kotlin.math.abs

/**
 * Platform-agnostic Scarlet Gambit (`红藤秘弈`) in-match & shop state machine.
 * Ports `pilot.py`, `es_shop.py`, and `game.py:status/select` over injectable ports and [LayoutProfile].
 */
class PilotEngine(
    private val layout: LayoutProfile,
    private val ocr: ScreenOcrPort,
    private val handReader: HandReaderPort,
    private val input: InputPort,
    private val store: StateStorePort,
    private val stopSignal: StopSignal,
    private val clock: ClockAndSleep,
    private val logger: RunLogger,
    private val config: RunConfig = RunConfig(),
    private val nameChecker: NameChecker = NameChecker(),
) {
    var clicks: Int = 0
        private set
    var lastLog: String = ""
        private set

    private val knownShopNames: Set<String> = ValueShop.MODELED + MarketPolicy.LAGER.keys

    fun checkStop() {
        if (stopSignal.isStopRequested()) throw StopRequestedException()
    }

    private fun log(msg: String) {
        lastLog = msg
        logger.log(msg)
    }

    private fun click(x: Int, y: Int, delayMs: Long = 700L) {
        checkStop()
        input.tap(x, y)
        clicks++
        clock.sleepMs(delayMs)
    }

    private fun click(point: Point, delayMs: Long = 700L) = click(point.x, point.y, delayMs)

    fun compactText(lines: List<OcrLine>): String =
        lines.joinToString("|") { TraditionalToSimplified.normalize(it.text).replace(" ", "").replace("／", "/") }

    fun parseStatus(lines: List<OcrLine>): Map<String, String> {
        val text = lines.joinToString(" | ") { TraditionalToSimplified.normalize(it.text) }
        val result = HashMap<String, String>()
        for ((key, regex) in STATUS_PATTERNS) {
            val match = regex.find(text)
            if (match != null) {
                result[key] = match.groupValues.drop(1).joinToString("/")
            }
        }
        if ("me" !in result) {
            val anchor = lines.firstOrNull {
                "方" in it.text && it.cx < layout.myScoreAnchorMaxX && it.cy < layout.myScoreAnchorMaxY
            }
            if (anchor != null) {
                val nums = lines.filter {
                    NUMERIC_WITH_COMMA.matches(it.text.replace(" ", "")) &&
                        abs(it.cy - anchor.cy) < 25 &&
                        (it.cx - anchor.cx) in 1 until layout.myScoreAnchorDeltaMaxX
                }
                if (nums.isNotEmpty()) {
                    result["me"] = nums[0].text.filter { it.isDigit() }
                }
            }
        }
        return result
    }

    fun handSize(lines: List<OcrLine>): Int? {
        val hc = layout.requireValue(layout.handCounter, "handCounter")
        for (line in lines) {
            if (abs(line.cx - hc.centerX) <= hc.tolX && line.cy in hc.minY..hc.maxY) {
                val match = HAND_COUNTER_REGEX.matchEntire(compactText(listOf(line))) ?: continue
                val n = match.groupValues[1].toInt()
                val m = match.groupValues[2].toInt()
                if (n in 5..m && m <= 12) return n
            }
        }
        return null
    }

    fun isConfident(cards: List<RecognizedCard>, expected: Int? = null): Boolean =
        cards.size >= 5 &&
            (expected == null || cards.size == expected) &&
            cards.all { it.rankConf >= 0.8 && it.suitConf >= 0.6 }

    fun checkAction(kind: MoveKind, positions: List<Int>, size: Int, discards: Int) {
        if (positions.size !in 1..5 ||
            positions.any { it !in 1..size } ||
            positions.toSet().size != positions.size ||
            (kind == MoveKind.DISCARD && discards < 1)
        ) {
            throw PilotAbortException("选牌指令异常，未点击")
        }
    }

    fun displayedPrice(lines: List<OcrLine>, slotCenter: Point): Int? {
        val slots = layout.requireValue(layout.shopSlots, "shopSlots")
        val digits = ArrayList<Int>()
        for (line in lines) {
            if (abs(line.cy - slotCenter.y) > slots.displayedPriceTolY) continue
            val label = line.text.replace(" ", "")
            val merged = label.endsWith("购买")
            val targetX = if (merged) slotCenter.x else slotCenter.x + slots.displayedPriceSeparateOffsetX
            val tolX = if (merged) slots.displayedPriceMergedTolX else slots.displayedPriceSeparateTolX
            if (abs(line.cx - targetX) > tolX) continue
            val match = DISPLAYED_PRICE_REGEX.matchEntire(label)
            if (match != null) {
                digits.add(match.groupValues[1].toInt())
            }
        }
        return if (digits.size == 1) digits[0] else null
    }

    fun settledBalance(expected: Int): Int? {
        var balance = ocr.readMoney(freshFrame = true)
        for (delay in longArrayOf(900L, 800L, 800L, 1000L, 1000L)) {
            if (balance == expected) return balance
            clock.sleepMs(delay)
            checkStop()
            balance = ocr.readMoney(freshFrame = true)
        }
        return balance
    }

    fun stableMoney(freshFirst: Boolean = false): Int? {
        val a = ocr.readMoney(freshFrame = freshFirst)
        clock.sleepMs(250L)
        val b = ocr.readMoney(freshFrame = true)
        return if (a != null && a == b && a in 0..150) a else null
    }

    fun knowerSlotY(lines: List<OcrLine>): Int? {
        val kl = layout.requireValue(layout.knowerList, "knowerList")
        val label = lines.firstOrNull { "知情者" in it.text && it.cx < kl.labelMaxX && it.cy < kl.labelMaxY }
        return label?.let { it.cy + kl.firstSlotOffsetFromLabelY }
    }

    fun knowerPitch(heldCount: Int): Int {
        val kl = layout.requireValue(layout.knowerList, "knowerList")
        return if (heldCount <= 5) kl.pitchUpToFive else kl.pitchAboveFive
    }

    private fun rereadNameLine(region: Rect, targetCy: Int): String {
        val lines = ocr.readRegion(region, upscale = 2)
        return lines.minByOrNull { abs(it.cy - targetCy) }?.text.orEmpty()
    }

    fun parseShopSlot(lines: List<OcrLine>, slotCenter: Point): ShopItem? {
        val sl = layout.requireValue(layout.shopSlots, "shopSlots")
        val x = slotCenter.x
        val y = slotCenter.y
        val emptyRect = Rect(x + sl.emptyRectOffset.left, y + sl.emptyRectOffset.top, x + sl.emptyRectOffset.right, y + sl.emptyRectOffset.bottom)
        if (lines.any { "暂无道具" in TraditionalToSimplified.normalize(it.text) && it.cx > emptyRect.left && it.cx < emptyRect.right && it.cy > emptyRect.top && it.cy < emptyRect.bottom }) {
            return null
        }
        val names = lines.filter {
            abs(it.cx - (x + sl.titleOffsetX)) <= sl.titleTolX &&
                abs(it.cy - (y + sl.titleOffsetY)) <= sl.titleTolY
        }.map { TraditionalToSimplified.normalize(it.text) }
        val descRect = Rect(x + sl.descRectOffset.left, y + sl.descRectOffset.top, x + sl.descRectOffset.right, y + sl.descRectOffset.bottom)
        val desc = lines.filter {
            it.cx > descRect.left && it.cx < descRect.right && it.cy > descRect.top && it.cy < descRect.bottom
        }.joinToString("") { TraditionalToSimplified.normalize(it.text).replace(" ", "") }

        var check = nameChecker.shopName(if (names.size == 1) names[0] else "", desc, knownShopNames)
        val rawTitle = if (names.size == 1) NameChecker.hanzi(names[0]) else ""
        val partial = rawTitle.length < 2 || knownShopNames.any { it != rawTitle && rawTitle in it }
        if (check.name == null && (names.size != 1 || partial || "unconfirmed" in check.reason)) {
            val rereadRect = Rect(
                x + sl.rereadRectOffset.left,
                y + sl.rereadRectOffset.top,
                x + sl.rereadRectOffset.right,
                y + sl.rereadRectOffset.bottom,
            )
            check = nameChecker.shopName(rereadNameLine(rereadRect, y + sl.titleOffsetY), desc, knownShopNames)
        }
        val cardName = check.name ?: return null
        if (cardName !in ValueShop.MODELED && cardName !in MarketPolicy.LAGER) return null
        val lager = MarketPolicy.LAGER[cardName]
        if (lager != null && ("提升" !in desc || lager.handType.zhName !in desc)) return null

        val local = ocr.readShopPrice(slotCenter) ?: 99
        val full = displayedPrice(lines, slotCenter)
        if (full != null && local != 99 && local != full) return null
        val price = full ?: local
        if (price !in 1..18) return null
        return ShopItem(cardName, price, desc)
    }

    fun saleButton(pop: List<OcrLine>, y: Int, name: String, held: List<String>): OcrLine? {
        val kl = layout.requireValue(layout.knowerList, "knowerList")
        val allText = pop.joinToString("") { TraditionalToSimplified.normalize(it.text).replace(" ", "") }
        if (MarketPolicy.saleStatus(allText) == false) return null
        val buttons = pop.filter {
            abs(it.cx - kl.sellBtnExpectedX) < kl.sellBtnTolX &&
                abs(it.cy - y) <= kl.sellBtnTolY &&
                TraditionalToSimplified.normalize(it.text).trim() in SELL_LABELS
        }
        if (buttons.size != 1) return null
        val btn = buttons[0]
        val titles = pop.filter {
            abs(it.cx - kl.sellTitleExpectedX) < kl.sellTitleTolX &&
                abs(it.cy - btn.cy - kl.sellTitleOffsetY) < kl.sellTitleTolY
        }.map { TraditionalToSimplified.normalize(it.text).replace(" ", "") }
        val desc = pop.filter {
            it.cx in (kl.sellDescMinX + 1) until kl.sellDescMaxX &&
                it.cx - kl.sellDescCharWidthPx * it.text.replace(" ", "").length < kl.sellDescLeftEdgeMaxX &&
                it.cy in (btn.cy + kl.sellDescOffsetYTop + 1) until (btn.cy + kl.sellDescOffsetYBottom)
        }.sortedWith(compareBy<OcrLine> { it.cy }.thenBy { it.cx })
            .joinToString("") { TraditionalToSimplified.normalize(it.text) }

        var check = nameChecker.heldName(if (titles.size == 1) titles[0] else "", desc, held)
        if (check.name == null) {
            val rereadRect = Rect(
                btn.cx + kl.sellRereadOffset.left,
                btn.cy + kl.sellRereadOffset.top,
                btn.cx + kl.sellRereadOffset.right,
                btn.cy + kl.sellRereadOffset.bottom,
            )
            check = nameChecker.heldName(
                rereadNameLine(rereadRect, btn.cy + kl.sellTitleOffsetY),
                desc,
                held,
            )
        }
        if (check.name != name) {
            log("出售核对 $name ${check.reason} | 描述 ${desc.take(40)}")
        }
        return if (check.name == name) btn else null
    }

    fun shopReady(lines: List<OcrLine>): Boolean {
        val nextBtn = layout.requirePoint(layout.shopNextRoundButton, "shopNextRoundButton")
        val tolX = layout.requireValue(layout.shopNextRoundTolX, "shopNextRoundTolX")
        val tolY = layout.requireValue(layout.shopNextRoundTolY, "shopNextRoundTolY")
        val text = compactText(lines)
        return "桌边服务" in text &&
            "领取" !in text &&
            "确认" !in text &&
            lines.any {
                it.text.replace(" ", "") == "下一回合" &&
                    abs(it.cx - nextBtn.x) < tolX &&
                    abs(it.cy - nextBtn.y) < tolY
            }
    }

    fun sellKnower(state: MutableStateRef, sellIndex: Int, money: Int, itemPrice: Int): Boolean {
        val kl: KnowerListLayout = layout.requireValue(layout.knowerList, "knowerList")
        val current = state.value
        val targetKnower = current.knowers[sellIndex]
        val expected = ValueShop.refund(targetKnower) ?: return false
        if (money + expected < itemPrice) return false
        val shopLines = ocr.readFullScreen()
        val y0 = knowerSlotY(shopLines) ?: return false
        if (y0 !in kl.validFirstSlotMinY..kl.validFirstSlotMaxY) return false

        val order = current.knowers.indices.sortedBy { abs(it - sellIndex) }
        for (j in order) {
            val y = y0 + j * knowerPitch(current.knowers.size)
            click(kl.slotX, y, 1000L)
            val lines = ocr.readFullScreen()
            val pop = lines.filter {
                it.cx > kl.popupMinX && it.cx < kl.popupMaxX &&
                    it.cy > y + kl.popupOffsetYTop && it.cy < y + kl.popupOffsetYBottom
            }
            val btn = saleButton(pop, y, targetKnower.name, current.knowers.map { it.name })
            if (btn != null) {
                val prices = pop.mapNotNull { l ->
                    if (abs(l.cx - kl.sellPriceExpectedX) < kl.sellPriceTolX &&
                        abs(l.cy - btn.cy) < kl.sellPriceTolY
                    ) {
                        SELL_PRICE_TEXT.matchEntire(l.text.trim())?.groupValues?.get(1)?.toIntOrNull()
                    } else {
                        null
                    }
                }
                val shown = if (prices.size == 1) prices[0] else ocr.readSellPrice(Point(btn.cx, btn.cy))
                if (shown == expected) {
                    click(btn.cx, btn.cy, 1300L)
                    val after = settledBalance(money + shown)
                    val afterText = compactText(ocr.readFullScreen())
                    val countMatch = KNOWER_COUNT_REGEX.find(afterText)
                    if (after != money + shown || countMatch == null || countMatch.groupValues[1].toInt() != current.knowers.size - 1) {
                        throw PilotAbortException("出售结果未确认，停止")
                    }
                    val newKnowers = current.knowers.filterIndexed { idx, _ -> idx != sellIndex }
                    val newOwned = removeFirst(current.owned, targetKnower.name)
                    state.value = current.copy(knowers = newKnowers, owned = newOwned)
                    store.save(state.value)
                    log("出售 ${targetKnower.name} 返还 $shown 余额 $after")
                    return true
                }
            }
            click(kl.popupDismissPoint, 800L)
            val checkLines = ocr.readFullScreen()
            if (!shopReady(checkLines) || checkLines.any { it.text.trim() in SELL_LABELS }) {
                throw PilotAbortException("出售弹窗未关闭，停止")
            }
            if (btn != null) break
        }
        log("取消换卡，名称或售价未确认 ${targetKnower.name}")
        return false
    }

    private fun selectCards(desired: List<Int>, before: List<RecognizedCard>) {
        // handleHand() verified `again` has no selected cards, so tap desired indices upfront.
        for (i in desired.sorted()) {
            val c = before[i - 1]
            click(c.x, c.y, 130L)
        }
        if (!config.verifySelection) {
            clock.sleepMs(360L)
            return
        }
        val desiredSet = desired.toSet()
        var got: Set<Int>? = null
        for (attempt in 0 until 4) {
            clock.sleepMs(300L)
            val (h, scanned) = handReader.scanSelection(before)
            if (scanned == null) continue
            clock.sleepMs(180L)
            val (other, confirmed) = handReader.scanSelection(before)
            if (other.size != h.size || confirmed != scanned) {
                got = null
                continue
            }
            got = scanned
            if (got == desiredSet) return
            if (attempt == 3 || desiredSet.any { it !in 1..h.size }) break
            for (i in ((got - desiredSet) + (desiredSet - got)).sorted()) {
                val c = if (i !in got) before[i - 1] else h[i - 1]
                click(c.x, c.y - (if (i in got) layout.raisedCardTapOffsetY else 0), 130L)
            }
        }
        if (got == null) throw PilotAbortException("选牌后牌面或位置无法确认，未出牌")
        throw PilotAbortException("选中不符: 想要 ${desired.sorted()} 实际 ${got.sorted()}，未出牌")
    }

    private fun handleHand(state: MutableStateRef, lines: List<OcrLine>) {
        val status = parseStatus(lines)
        val rnd = status["round"] ?: state.value.banner ?: throw PilotAbortException("回合未识别")
        if (state.value.selecting) {
            val resetAnchor = layout.requirePoint(layout.resetButtonAnchor, "resetButtonAnchor")
            val tolX = layout.requireValue(layout.resetButtonTolX, "resetButtonTolX")
            val tolY = layout.requireValue(layout.resetButtonTolY, "resetButtonTolY")
            val reset = lines.firstOrNull {
                it.text.trim() == "重置" &&
                    abs(it.cx - resetAnchor.x) < tolX &&
                    abs(it.cy - resetAnchor.y) < tolY
            }
            if (reset != null) {
                log("选牌异常，重置后重新识别")
                click(reset.cx, reset.cy)
            }
            state.value = state.value.copy(selecting = false)
            store.save(state.value)
            return
        }

        val hand = handReader.readHand(waitStable = true)
        val expected = handSize(lines)
        if (!isConfident(hand, expected)) {
            val nextUnsure = state.value.unsure + 1
            state.value = state.value.copy(unsure = nextUnsure)
            if (nextUnsure < 8) {
                clock.sleepMs(800L)
                return
            }
            throw PilotAbortException("手牌不确定: 识别=${hand.size}, 界面=$expected")
        }
        var st = state.value.copy(unsure = 0)
        if (hand.any { it.selected }) throw PilotAbortException("已选牌，检查状态")
        val cards = hand.map { it.card }
        if (st.curRound != rnd) {
            st = st.copy(
                curRound = rnd,
                disc = st.maxDisc,
                plays = st.maxPlays,
                pred = 0,
                seen = emptyList(),
            )
        }
        status["plays"]?.toIntOrNull()?.takeIf { it in 0..7 }?.let { st = st.copy(plays = it) }
        status["discards"]?.toIntOrNull()?.takeIf { it in 0..7 }?.let { st = st.copy(disc = it) }
        if (st.plays < 1) throw PilotAbortException("无出牌次数")

        val myRect = layout.requireRect(layout.myScoreRect, "myScoreRect")
        val oppRect = layout.requireRect(layout.oppScoreRect, "oppScoreRect")
        val me = ocr.readNumber(myRect, freshFrame = false)
        val (rStr, nStr) = rnd.split("/")
        var opp = ocr.readNumber(oppRect, freshFrame = false)
        if (st.verifiedRound != rnd || opp != st.verifiedTarget) {
            val previous = if (st.verifiedRound != rnd) st.verifiedTarget else null
            opp = TargetGuard.confirmedTarget(
                first = opp,
                readAgain = { ocr.readNumber(oppRect, freshFrame = true) },
                previous = previous,
                full = status["opp"],
                log = ::log,
            ) ?: throw PilotAbortException("目标分未确认")
            st = st.copy(verifiedRound = rnd, verifiedTarget = opp)
            log("目标已核对 $rnd $opp")
        }
        if (me == null || me != st.pred) {
            val checkMe = ocr.readNumber(myRect, freshFrame = true)
            if (me == null || checkMe != me) throw PilotAbortException("我方分数未确认")
        }
        if (me >= opp!!) {
            val wait = st.wonWait + 1
            st = st.copy(wonWait = wait)
            state.value = st
            if (wait > 10) throw PilotAbortException("分数异常（我方>=对方但没出胜利画面）")
            clock.sleepMs(1200L)
            return
        }
        st = st.copy(wonWait = 0, lastPlay = st.plays == 1)
        val updatedTargets = st.targets.toMutableMap()
        val roundMap = (updatedTargets[nStr] ?: emptyMap()).toMutableMap()
        roundMap[rStr] = opp
        updatedTargets[nStr] = roundMap
        st = st.copy(targets = updatedTargets)

        val move = if (config.enhanced) {
            if (st.balanceRound != rnd) {
                val money = ocr.readMoney(freshFrame = false)
                st = st.copy(
                    money = money?.takeIf { it in 0..150 },
                    balanceRound = rnd,
                )
            }
            if (st.seen.isEmpty()) {
                val baseHand = maxOf(1, cards.size - st.knowers.count { it.name == "特权" })
                st = st.copy(baseHand = baseHand, maxPlays = st.plays)
            }
            EsPlayEngine.choose(cards, st, opp - me)
        } else {
            ClassicStrategy.plan(cards, st, opp - me)
        }
        checkAction(move.kind, move.positions, cards.size, st.disc)
        log("$rnd $me / $opp 出弃 ${st.plays} ${st.disc} ${cards.joinToString(" ")} ${move.eval.handType.zhName} ${move.eval.score} ${move.kind} ${move.positions}")
        checkStop()

        val again = handReader.readHand(waitStable = false)
        if (!isConfident(again, cards.size) || again.any { it.selected } || again.map { it.card } != cards) {
            throw PilotAbortException("手牌变化")
        }
        st = st.copy(selecting = true)
        state.value = st
        store.save(st)
        selectCards(move.positions, again)
        st = st.copy(selecting = false)

        if (move.kind == MoveKind.PLAY) {
            click(layout.requirePoint(layout.playButton, "playButton"), 200L)
            val updatedKnowers = st.knowers.map { k ->
                when {
                    k.name == "双射之冠" && move.eval.handType in ClassicStrategy.PAIR_HANDS -> k.copy(red = k.red + 8)
                    k.name == "饱和集" && move.eval.scoringCards.size == 5 -> k.copy(red = k.red + 4)
                    else -> k
                }
            }
            val played = st.played.toMutableMap()
            played[move.eval.handType] = (played[move.eval.handType] ?: 0) + 1
            st = st.copy(
                knowers = updatedKnowers,
                pred = me + move.eval.score,
                plays = st.plays - 1,
                played = played,
            )
        } else {
            click(layout.requirePoint(layout.discardButton, "discardButton"), 200L)
            st = st.copy(disc = st.disc - 1)
        }
        val extendedSeen = st.seen + move.positions.map { cards[it - 1] }
        st = st.copy(seen = extendedSeen, lastDiscards = st.disc)
        state.value = st
        store.save(st)
        clock.sleepMs(if (move.kind == MoveKind.PLAY) 2600L else 1000L)
    }

    private fun runEsShop(state: MutableStateRef): Boolean {
        val sl: ShopSlotLayout = layout.requireValue(layout.shopSlots, "shopSlots")
        val rerollBtn = layout.requirePoint(layout.shopRerollButton, "shopRerollButton")
        val rerollTolX = layout.requireValue(layout.shopRerollTolX, "shopRerollTolX")
        val rerollTolY = layout.requireValue(layout.shopRerollTolY, "shopRerollTolY")
        val rnd = state.value.curRound?.split("/")?.get(0)?.toIntOrNull() ?: return false
        var rerolls = 0
        for (step in 0 until 12) {
            checkStop()
            var lines = ocr.readFullScreen()
            if (!shopReady(lines)) return false
            val countMatch = KNOWER_COUNT_REGEX.find(compactText(lines))
            if (countMatch == null) {
                log("知情者数量未确认，跳过交易")
                return true
            }
            val n = countMatch.groupValues[1].toInt()
            val slots = countMatch.groupValues[2].toInt()
            var st = state.value
            if (n == st.knowers.size + 1 && st.pending != null) {
                st = st.copy(knowers = st.knowers + st.pending, pending = null)
            }
            if (n != st.knowers.size || n > slots || slots !in 1..9) {
                log("知情者数量不符，跳过交易")
                return true
            }
            st = st.copy(slots = slots)
            state.value = st
            store.save(st)
            var money = stableMoney() ?: stableMoney() ?: return false
            val items = sl.buyButtons.map { parseShopSlot(lines, it) }
            val policy = ValueShop(st, money, rnd, ValueShop.TARGETS)
            val decision = policy.choose(items, rerolls)
            log("E_s商店 $money ${items.filterNotNull().map { it.name to it.price }} $decision")
            when (decision) {
                ShopDecision.Leave -> return true
                ShopDecision.Reroll -> {
                    val hasReroll = lines.any {
                        it.text.trim() == "更换" &&
                            abs(it.cx - rerollBtn.x) < rerollTolX &&
                            abs(it.cy - rerollBtn.y) < rerollTolY
                    }
                    if (!hasReroll) return true
                    click(rerollBtn, 1550L)
                    if (stableMoney(freshFirst = true) != money - 4 - rerolls) {
                        log("更换未确认")
                        return false
                    }
                    rerolls++
                    continue
                }
                is ShopDecision.Buy, is ShopDecision.Swap -> {
                    val slotIdx = if (decision is ShopDecision.Buy) decision.slot else (decision as ShopDecision.Swap).slot
                    val item = items[slotIdx] ?: return false
                    val btnPos = sl.buyButtons[slotIdx]
                    if (decision is ShopDecision.Swap) {
                        if (!sellKnower(state, decision.sellIndex, money, item.price)) {
                            return shopReady(ocr.readFullScreen())
                        }
                        money = stableMoney() ?: return false
                        lines = ocr.readFullScreen()
                        if (!shopReady(lines) || money < item.price) return false
                    } else if (money < item.price) {
                        return false
                    }
                    val verify = parseShopSlot(lines, btnPos)
                    if (verify == null || verify.name != item.name || verify.price != item.price) {
                        log("购买前核对失败 ${item.name}")
                        return false
                    }
                    val rec = if (item.name in MarketPolicy.LAGER) null else policy.recFor(item)
                    state.value = state.value.copy(pending = rec)
                    store.save(state.value)
                    click(btnPos, 1250L)
                    val after = settledBalance(money - item.price)
                    if (after != money - item.price) {
                        log("交易待核实 $money ${item.name} ${item.price} $after")
                        return false
                    }
                    var next = state.value
                    if (rec != null) {
                        next = next.copy(knowers = next.knowers + rec)
                    } else {
                        val lager = MarketPolicy.LAGER.getValue(item.name)
                        val cur = next.levelOf(lager.handType)
                        next = next.copy(levels = next.levels + (lager.handType to HandLevel(cur.blue + lager.blue, cur.red + lager.red)))
                    }
                    next = next.copy(pending = null, owned = next.owned + item.name)
                    state.value = next
                    store.save(next)
                    log("买入 ${item.name} ${item.price} $after")
                }
            }
        }
        return shopReady(ocr.readFullScreen())
    }

    private fun runClassicShop(state: MutableStateRef): Boolean {
        val rerollBtn = layout.requirePoint(layout.shopRerollButton, "shopRerollButton")
        val rerollTolX = layout.requireValue(layout.shopRerollTolX, "shopRerollTolX")
        val nextBtn = layout.requirePoint(layout.shopNextRoundButton, "shopNextRoundButton")
        val nextTolX = layout.requireValue(layout.shopNextRoundTolX, "shopNextRoundTolX")
        val nextTolY = layout.requireValue(layout.shopNextRoundTolY, "shopNextRoundTolY")

        for (turn in 0 until 7) {
            checkStop()
            val lines = ocr.readFullScreen()
            val text = compactText(lines)
            if ("桌边服务" !in text || "下一回合" !in text || "领取" in text || "确认" in text) return false
            var money = ocr.readMoney(freshFrame = true)
            val countMatch = KNOWER_COUNT_REGEX.find(text)
            var st = state.value
            if (countMatch != null) {
                val n = countMatch.groupValues[1].toInt()
                val slots = countMatch.groupValues[2].toInt()
                if (n == st.knowers.size + 1 && st.pending != null) {
                    st = st.copy(knowers = st.knowers + st.pending, pending = null)
                }
                while (n > st.knowers.size) {
                    st = st.copy(knowers = st.knowers + Knower(id = "named", name = "未知知情者"))
                }
                if (n < st.knowers.size) {
                    st = st.copy(knowers = st.knowers.take(n))
                }
                if (n != st.knowers.size) {
                    log("知情者数量不符 $text")
                    return false
                }
                st = st.copy(slots = slots)
            }
            state.value = st
            store.save(st)
            var rows = MarketPolicy.offers(st, lines, layout)
            if (config.enhanced) rows = MarketPolicy.selectLagers(st, rows)
            if (money == null) {
                clock.sleepMs(800L)
                money = ocr.readMoney(freshFrame = true)
            }
            if (money == null && turn > 0) return true
            if (money == null || money > 150) {
                log("停止，钱读不到 $money")
                return false
            }

            var bought = false
            for (row in rows) {
                val pos = Point(row.x, row.y)
                val local = ocr.readShopPrice(pos) ?: 99
                val full = displayedPrice(lines, pos)
                if (full != null && local != 99 && local != full) continue
                val cost = full ?: local
                if (cost == 99) continue
                if (!MarketPolicy.affordable(row.weight, cost, money, row.knower != null, countMatch != null)) continue
                val verify = ocr.readFullScreen()
                val stillThere = MarketPolicy.offers(st, verify, layout).any {
                    it.name == row.name && it.x == row.x && it.y == row.y
                }
                if (!stillThere || "下一回合" !in compactText(verify)) return false
                if (displayedPrice(verify, pos).let { it != null && it != cost }) continue
                state.value = st.copy(pending = row.knower)
                store.save(state.value)
                click(pos, 1250L)
                val after = settledBalance(money - cost)
                if (after != money - cost) {
                    log("交易待核实 $money ${row.name} $cost $after")
                    return false
                }
                var next = state.value
                if (row.knower != null) {
                    next = next.copy(knowers = next.knowers + row.knower)
                } else {
                    val lager = MarketPolicy.LAGER.getValue(row.name)
                    val cur = next.levelOf(lager.handType)
                    next = next.copy(levels = next.levels + (lager.handType to HandLevel(cur.blue + lager.blue, cur.red + lager.red)))
                }
                next = next.copy(pending = null, owned = next.owned + row.name)
                state.value = next
                store.save(next)
                log("买入 ${row.name} $cost $after")
                bought = true
                break
            }
            if (bought) continue

            val hasReroll = lines.any { it.text.trim() == "更换" && abs(it.cx - rerollBtn.x) < rerollTolX }
            if (money >= MarketPolicy.REROLL_MIN && turn < MarketPolicy.REROLL_TURNS && hasReroll) {
                click(rerollBtn, 1550L)
                if (ocr.readMoney(freshFrame = true) == money) {
                    log("更换未确认")
                    return false
                }
                continue
            }
            return lines.any {
                it.text.replace(" ", "") == "下一回合" &&
                    abs(it.cx - nextBtn.x) < nextTolX &&
                    abs(it.cy - nextBtn.y) < nextTolY
            }
        }
        return false
    }

    private fun handleShop(state: MutableStateRef): Boolean {
        val round = state.value.curRound.orEmpty()
        return if (config.enhanced && ES_SHOP_ROUNDS.matches(round)) {
            runEsShop(state)
        } else {
            runClassicShop(state)
        }
    }

    fun runUntilMenu(initialState: GameState = store.load()) {
        val state = MutableStateRef(initialState)
        // Count idle rounds instead of a wall-clock window: one OCR pass takes 20s+ on slow
        // devices, which used to burn the whole 24s window before a single frame was evaluated.
        var idleRounds = 0
        var lastText = ""
        while (idleRounds < 5) {
            checkStop()
            val lines = ocr.readFullScreen()
            val t = compactText(lines)
            lastText = t
            when {
                "购买铁币" in t || "补充" in t || "行程不足" in t -> {
                    val cancel = lines.firstOrNull { it.text.trim() == "取消" }
                    if (cancel != null) click(cancel.cx, cancel.cy)
                    log("停止，补充提示")
                    return
                }
                // The level-select page also carries a "结算" button for an unfinished run; treating
                // it like the end-of-match summary aborted the run at "难度 II / 当前进度 3/8".
                "关卡选择" in t && "继续游戏" in t -> {
                    val cont = lines.firstOrNull { it.text.replace(" ", "").trim() == "继续游戏" }
                    if (cont != null) {
                        log("继续上局")
                        click(cont.cx, cont.cy, 1200L)
                    } else {
                        clock.sleepMs(550L)
                        continue
                    }
                }
                "竞秘失败" in t || "领取奖励" in t || "重新挑战" in t || "红藤尽头" in t || "结算" in t ||
                    "窥秘度" in t || "最高传闻价值" in t || "知情者组合" in t -> {
                    log("停止，结算 ${t.take(250)}")
                    return
                }
                "桌边服务" in t && "下一回合" in t -> {
                    if (!handleShop(state)) return
                    click(layout.requirePoint(layout.shopNextRoundButton, "shopNextRoundButton"), 1300L)
                }
                "回合开始" in t && "对手得分" in t -> {
                    val match = ROUND_BANNER_REGEX.find(t)
                    if (match != null) {
                        state.value = state.value.copy(banner = match.groupValues[1])
                    }
                    click(layout.requirePoint(layout.roundBannerDismiss, "roundBannerDismiss"), 900L)
                }
                "剩余出牌次数" in t || ("胜利奖励" in t && "秘密线索" in t) -> {
                    val st = state.value
                    if (st.curRound != st.rewardedRound) {
                        val updatedKnowers = st.knowers.map { k ->
                            if (k.name == "苦修" && st.disc >= 3) {
                                k.copy(mult = kotlin.math.round((k.mult + 0.3) * 100.0) / 100.0)
                            } else {
                                k
                            }
                        }
                        val next = st.copy(knowers = updatedKnowers, rewardedRound = st.curRound)
                        state.value = next
                        store.save(next)
                        log("胜利 ${st.curRound}")
                    }
                    click(layout.requirePoint(layout.victoryDismiss, "victoryDismiss"), 1000L)
                }
                ("出牌" in t || "弃牌" in t) && ("对方" in t || "火漆" in t) && "回合" in t -> {
                    handleHand(state, lines)
                }
                else -> {
                    idleRounds++
                    clock.sleepMs(550L)
                    continue
                }
            }
            idleRounds = 0
        }
        log("停止，无法确认界面 ${lastText.take(300)}")
    }

    class MutableStateRef(var value: GameState)

    companion object {
        private val SELL_LABELS = setOf("出售", "卖出")
        private val SELL_PRICE_TEXT = Regex("\\+?(\\d{1,2})")
        private val KNOWER_COUNT_REGEX = Regex("知情者(\\d+)/(\\d+)")
        private val HAND_COUNTER_REGEX = Regex("(\\d{1,2})/(\\d{1,2})")
        private val DISPLAYED_PRICE_REGEX = Regex("[^0-9]{0,2}([1-9]|1[0-8])(?:[|丨]购买)?")
        private val ROUND_BANNER_REGEX = Regex("回合(\\d+/\\d+)")
        private val ES_SHOP_ROUNDS = Regex("(?:[1-9]|1[0-3])/14")
        private val NUMERIC_WITH_COMMA = Regex("[\\d,，]+")
        private val STATUS_PATTERNS = listOf(
            "round" to Regex("回合\\s*(\\d+)\\s*/\\s*(\\d+)"),
            "opp" to Regex("对方\\W*(\\d+)"),
            "me" to Regex("我方\\W*(\\d+)"),
            "plays" to Regex("出牌\\W*(\\d+)"),
            "discards" to Regex("弃牌\\W*(\\d+)"),
            "deck" to Regex("(\\d+)\\s*/\\s*52"),
        )

        private fun removeFirst(list: List<String>, target: String): List<String> {
            val idx = list.indexOf(target)
            return if (idx < 0) list else list.filterIndexed { i, _ -> i != idx }
        }
    }
}
