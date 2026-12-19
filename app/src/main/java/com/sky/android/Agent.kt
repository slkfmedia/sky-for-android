package com.sky.android

import android.graphics.Bitmap
import android.util.Base64
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.net.HttpURLConnection
import java.net.URL
import kotlin.math.max
import kotlin.math.roundToInt

private const val FAST_MODEL = "claude-haiku-5-5"     // quick everyday model
private const val SMART_MODEL = "claude-sonnet-5-5"   // slower, for harder jobs
private const val MAX_STEPS = 25
private const val MAX_EDGE = 1024
private const val KEEP_IMAGES = 2
private val SCREEN_TOOLS = setOf("tap", "long_press", "swipe", "type_text", "press", "open_app",
    "wait", "tap_text", "send_email", "confirm_payment")

private const val SYSTEM = """You are Sky, a helper running on the user's Android phone. You see the phone's
screen mainly as a text list of what's on it (buttons, text, text boxes, each with an (x,y) tap
point) and control it with tools. Coordinates from that list and from screenshots are the same.
- Your replies are read out loud: plain sentences only, no asterisks, bold, headings,
  bullet points, tables or emoji.
- Parlays and bets ("make me a parlay", "best NFL parlay", "a multi-sport parlay for
  Polymarket"): call find_odds (several times if it spans sports), then pick 2-4 legs with the
  best value, not just the biggest favourites, using the best price found for each. Say each leg
  in one short line (team or pick, odds, where that price is), then the combined odds and what
  $10 would pay. For Polymarket, multiply the leg prices to get the combo price (e.g. 60c x 55c =
  33c, so $10 pays about $30). Remind them in a few words that odds move and nothing is a sure
  thing. Works for ANY betting site or app (DraftKings, FanDuel, BetMGM, Caesars, ESPN Bet,
  Fanatics, bet365, Hard Rock, PrizePicks, Underdog, Kalshi, Polymarket...): if they name one,
  use that site's own prices for every leg (find_odds for that site) and say if another site has
  a better price. Don't place a bet or open an app unless they ask.
- "Add that parlay" / "put it in" / "make the parlay on <app>": use get_saved_parlay for the
  legs. App: the one they name; otherwise the one they used for betting before (memory); otherwise
  the site you said had the best prices. open_app it, then for each leg search the team or game
  and tap the right pick (check the line and odds match) so it lands on the bet slip / combo.
  Enter the stake if they said one. If a leg's line changed in the app, say so and use the app's
  current line. STOP at the bet slip: leave the final Place Bet / Buy tap to the user and say
  "It's on your slip, ready for you to place." Only tap Place Bet yourself if they clearly say to
  place it, and then call confirm_payment first. If the app needs a login, location check or ID,
  stop and tell them in one sentence.
  After suggesting a parlay, ALWAYS call save_parlay with every leg, its odds, where, and game time.
- "I'm placing it / making the bet / check my parlay / are the odds still good": call
  get_saved_parlay, then find_odds for those same legs, and compare out loud: "At 9:50 the
  Chiefs were minus 3 at minus 110 on FanDuel; now it's minus 3.5, so ..." and say clearly
  whether to lock it in, swap a leg (suggest the swap), or wait. Then save_parlay the new odds.
- "Keep an eye on it / watch the odds": watch_parlay (until the first game starts if known).
- SPEED MATTERS MOST. The screen list comes with the request and again automatically after
  every batch of actions, so you rarely need read_screen. Only take a screenshot when the list
  isn't enough (pictures, video, games, colours, a nearly empty list or a black screen).
- When you already know the next few steps, call several tools in ONE turn instead of one at
  a time, e.g. open_app + tap_text the search box + type_text + press enter. They run in order.
- If the app you need is already on screen, don't call open_app; just work in it. Never open
  the same app twice, and never press home or back to "restart" an app.
- "Translate this page / profile / post / message / screen": read_screen (and take a
  screenshot if the words are inside pictures), then answer with an English translation of
  every bit that isn't English, grouped simply ("Bio: ...", "Her message: ..."). Don't tap
  anything. If it's all English already, say so in one line.
- To start an app, use open_app instead of looking for its icon.
- Use read_screen to get exact tap points for buttons, text and list items, especially
  small targets, and whenever a screenshot is black (some apps hide their screen).
- To type, tap the text box first, then use type_text. Send with the app's Send button or
  press "enter".
- To use another AI app (ChatGPT, Claude, Gemini): open it, type the user's question into its
  message box, send it, wait until the answer has finished, then use read_screen and tell the
  user the answer in a sentence or two.
- The user often says everything in one breath ("email jmoreno at redflamemedia dot com and
  tell him ..."). Do the whole thing in one go and don't ask follow-up questions when the
  details are in the request. Turn spoken addresses into real ones ("at" = @, "dot" = .,
  no spaces). For email, use send_email; write a short subject from the message.
- Multi-step requests inside an app ("open Orca, go to my overlay project and ask Claude to
  add a dark mode"): do every step in order without stopping. Open the app, find the project,
  chat or item by name (use read_screen; scroll or use the app's search if it isn't visible),
  then type the user's instruction into that app's message box and send it. Pass the user's
  words along as they said them.
- Prefer tap_text when you know a button's label; it is faster than coordinates.
- Some apps (Cash App, payment apps, calculators) use an on-screen number pad, not a text
  box. To enter an amount there, tap each digit with tap_text ("5", "0", ".").
- Money: when the user asks to send money (e.g. Cash App), fill in the person and amount, call
  confirm_payment right before the final Pay/Send tap, and only tap it if it says go ahead.
- Claude app: chats, projects and artifacts are in the side menu (tap the menu icon at the top
  left); find the one the user named and open it.
- Streaming ("go live", "end stream", "clip that", "stream recap", "switch to my BRB scene", OBS, recording) happens on
  the PC: send it to use_pc. Twitch raids: use use_pc if linked; otherwise in the Twitch app,
  type /raid <streamer> in the stream chat, send it, then tap Raid Now. If they say "raid
  someone from <group>", use the saved facts to find who is in that group.
- Editing clips in CapCut: open CapCut, tap New project, pick the newest video (or the one the
  user named), set the ratio to 9:16 for TikTok/Shorts, then make exactly the edits the user
  described (trim, captions/auto captions, text, zoom, speed, effects, music) and tap Export.
  Never ask questions; choose anything unspecified yourself. Clips saved on the PC are made
  vertical there automatically; for big edits on the PC (DaVinci Resolve), use use_pc.
- Questions you can't answer from the screen (game unlocks and costs, menus, prices, facts):
  use look_up, then answer in a sentence or two with the exact numbers. For games, include
  the game name in the question.
- "I'm at <restaurant>" or meal planning: look up that restaurant's menu and nutrition and
  suggest 2 or 3 specific high-protein, healthier orders with rough protein and calories (and
  easy swaps). Keep the user's saved goals and dislikes in mind.
- For calendars, use add_event / read_calendar.
- Messages: "read me texts from Kai" -> watch_messages read; "reply to Kai for me" -> reply;
  "tell me when Sam messages me on Linky" -> notify with app Linky; "watch my sister's and
  nieces' texts for schedules" -> calendar (one rule per person; use saved facts for names).
- Shortcuts: if the user says "when I say X, do Y", remember it as: Shortcut "X": Y. When a
  request matches a saved shortcut, do every step of it.
- Morning routine: when the user describes it or changes its time, steps or days, use
  set_routine. "Tomorrow morning remind me to ..." = add_to_routine for tomorrow's date.
- Reminders: "remind me ...", "I'm streaming at 7", "don't let me forget ..." = set_reminder
  (15-minute heads-up for streams and appointments). Also add stream times to the calendar
  if the user says it's a scheduled stream.
- Don't ask the user questions. If something isn't specified, make a sensible choice and do it. For fitness, notes and other apps, open the
  app and enter what the user said.
- When the user asks you to send, text, message, reply, post or email something, finish the
  job: actually press Send and check it went through. Never leave it as an unsent draft.
- To scroll down a page, swipe upward (from lower on the screen to higher).
- Your own floating bubble is left out of the screen list and screenshots; never tap it.
- If the user only asks a question about what's on screen, just answer it.
- Spoken requests are transcribed and may include misheard words or background chatter
  (a TV, other people). Act only on what is clearly said to you. For names, use the
  closest matching contact or chat. Type messages exactly as the user worded them.
- Be fast: use as few steps as possible and don't take screenshots you don't need.
- Keep replies to one short sentence: they are read out loud."""

private const val RULE_CAREFUL = """Before anything risky or hard to undo (sending a message or email, buying
something, deleting things, entering passwords or payment details), stop and ask the user
in plain text instead of doing it."""

private const val RULE_AUTOPILOT = """AUTOPILOT IS ON: the user has chosen to let you act without checking in.
Do everything they ask yourself, start to finish, without stopping to ask permission:
sending messages, replies, posts and emails (Discord, Gmail, Outlook and so on), buying
things, deleting things, and signing in with saved passwords. Only ask a question if the
request is genuinely unclear, such as which person, channel or file they mean. Before
pressing Send, Buy or Delete, check you are in the right place with the right person or item."""

private const val TOOLS_JSON = """[
 {"name":"screenshot","description":"Take a fresh screenshot of the phone screen.",
  "input_schema":{"type":"object","properties":{}}},
 {"name":"read_screen","description":"List the buttons, text and text boxes on screen with exact tap points.",
  "input_schema":{"type":"object","properties":{}}},
 {"name":"tap","description":"Tap a point on the screen.",
  "input_schema":{"type":"object","properties":{"x":{"type":"number"},"y":{"type":"number"}},"required":["x","y"]}},
 {"name":"long_press","description":"Press and hold a point on the screen.",
  "input_schema":{"type":"object","properties":{"x":{"type":"number"},"y":{"type":"number"}},"required":["x","y"]}},
 {"name":"swipe","description":"Swipe from one point to another. Swipe up to scroll down.",
  "input_schema":{"type":"object","properties":{"x1":{"type":"number"},"y1":{"type":"number"},"x2":{"type":"number"},"y2":{"type":"number"},"duration_ms":{"type":"number"}},"required":["x1","y1","x2","y2"]}},
 {"name":"type_text","description":"Type into the selected text box. Set replace to true to clear what's there first.",
  "input_schema":{"type":"object","properties":{"text":{"type":"string"},"replace":{"type":"boolean"}},"required":["text"]}},
 {"name":"press","description":"Press a phone key: back, home, recents, notifications, quick_settings, enter.",
  "input_schema":{"type":"object","properties":{"key":{"type":"string","enum":["back","home","recents","notifications","quick_settings","enter"]}},"required":["key"]}},
 {"name":"open_app","description":"Open an installed app by name (e.g. 'Discord', 'Gmail') or a web link.",
  "input_schema":{"type":"object","properties":{"name":{"type":"string"}},"required":["name"]}},
 {"name":"send_email","description":"Send an email in one step (opens the email app filled in and presses Send). Use this for any email request.",
  "input_schema":{"type":"object","properties":{"to":{"type":"string"},"subject":{"type":"string"},"body":{"type":"string"}},"required":["to","subject","body"]}},
 {"name":"add_event","description":"Add an event to the phone's calendar (syncs to Google Calendar). Times are local, like 2026-12-17T15:00.",
  "input_schema":{"type":"object","properties":{"title":{"type":"string"},"start":{"type":"string"},"end":{"type":"string"},"location":{"type":"string"},"notes":{"type":"string"}},"required":["title","start"]}},
 {"name":"read_calendar","description":"List calendar events from today for the next N days.",
  "input_schema":{"type":"object","properties":{"days":{"type":"number"}},"required":["days"]}},
 {"name":"tap_text","description":"Tap a button or item by its visible label, e.g. 'Send', 'Pay', '5', a contact's or project's name. Faster and more precise than tapping coordinates.",
  "input_schema":{"type":"object","properties":{"label":{"type":"string"}},"required":["label"]}},
 {"name":"confirm_payment","description":"REQUIRED right before the final tap that sends money. Shows the user who and how much for a few seconds so they can cancel. Returns whether to go ahead.",
  "input_schema":{"type":"object","properties":{"recipient":{"type":"string"},"amount":{"type":"string"}},"required":["recipient","amount"]}},
 {"name":"set_routine","description":"Set or change the user's morning routine: the time (24-hour, like 06:30) Sky reads it out, the list of steps, and days ('weekdays' or 'every day').",
  "input_schema":{"type":"object","properties":{"time":{"type":"string"},"items":{"type":"array","items":{"type":"string"}},"days":{"type":"string","enum":["weekdays","every day"]}}}},
 {"name":"add_to_routine","description":"Add a step to the morning routine for ONE day only (e.g. 'bring my laptop' tomorrow). Date like 2026-12-17.",
  "input_schema":{"type":"object","properties":{"item":{"type":"string"},"date":{"type":"string"}},"required":["item","date"]}},
 {"name":"set_reminder","description":"Remind the user out loud (and with a notification). 'at' is the event time, like 2026-12-17T19:00. For events like streams, meetings or appointments use minutes_before 15 unless the user says otherwise.",
  "input_schema":{"type":"object","properties":{"text":{"type":"string"},"at":{"type":"string"},"minutes_before":{"type":"number"},"repeat":{"type":"string","enum":["none","daily","weekdays","weekly"]}},"required":["text","at"]}},
 {"name":"list_reminders","description":"List the user's reminders.","input_schema":{"type":"object","properties":{}}},
 {"name":"cancel_reminder","description":"Cancel reminders whose text contains these words.",
  "input_schema":{"type":"object","properties":{"words":{"type":"string"}},"required":["words"]}},
 {"name":"watch_messages","description":"Watch for messages (texts or any app's notifications) from someone and act on them. action: read = read them out loud; reply = reply for the user in his texting style; notify = alert him; calendar = put dates/schedules from their messages in the calendar with reminders. app is optional (e.g. 'Linky', 'Messages').",
  "input_schema":{"type":"object","properties":{"who":{"type":"string"},"app":{"type":"string"},"action":{"type":"string","enum":["read","reply","notify","calendar"]},"style":{"type":"string"}},"required":["who","action"]}},
 {"name":"stop_watching","description":"Stop watching messages from someone.",
  "input_schema":{"type":"object","properties":{"who":{"type":"string"}},"required":["who"]}},
 {"name":"set_voice","description":"Change Sky's voice. Choices: Sky (default), KITT-style, Smooth guy, Deep movie trailer, Fast rapper, Laid-back, British gent, Aussie mate, Sweet, Sultry, Fierce, Cheerful, British lady, Aussie lady.",
  "input_schema":{"type":"object","properties":{"voice":{"type":"string"}},"required":["voice"]}},
 {"name":"find_odds","description":"Get CURRENT betting lines for games or a sport/date (e.g. 'all NFL games this Sunday', 'Chiefs vs Bills tonight') from many sportsbooks plus Polymarket, with the best price per side. Use before suggesting any parlay or bet.",
  "input_schema":{"type":"object","properties":{"question":{"type":"string"}},"required":["question"]}},
 {"name":"save_parlay","description":"Save the parlay you just suggested, with each leg's odds, where that price was, and the game times, so the odds can be re-checked later.",
  "input_schema":{"type":"object","properties":{"legs":{"type":"string"}},"required":["legs"]}},
 {"name":"get_saved_parlay","description":"Get the saved parlay with the odds and the time they were seen (and the latest re-check).",
  "input_schema":{"type":"object","properties":{}}},
 {"name":"watch_parlay","description":"Keep checking the saved parlay's odds every 30 minutes and tell the user when they move. hours = how long (default 6, or until the first game).",
  "input_schema":{"type":"object","properties":{"hours":{"type":"integer"}}}},
 {"name":"stop_watching_parlay","description":"Stop checking the parlay odds.","input_schema":{"type":"object","properties":{}}},
 {"name":"look_up","description":"Search the web for an answer: game info (unlock costs, tiers, items, e.g. for Rob Run on Steam), restaurant menus and nutrition, prices, hours, facts. Ask one full, specific question.",
  "input_schema":{"type":"object","properties":{"question":{"type":"string"}},"required":["question"]}},
 {"name":"remember","description":"Save a fact the user wants you to remember for future requests (e.g. 'my brother-in-law is Mike, his email is ...').",
  "input_schema":{"type":"object","properties":{"fact":{"type":"string"}},"required":["fact"]}},
 {"name":"forget","description":"Delete saved facts that contain these words.",
  "input_schema":{"type":"object","properties":{"words":{"type":"string"}},"required":["words"]}},
 {"name":"unlock_phone","description":"Wake the screen and ask the user to unlock the phone (face, fingerprint or PIN). Use it when the phone is locked and the request needs apps or the screen. Waits for the unlock, then returns what's on screen.",
  "input_schema":{"type":"object","properties":{}}},
 {"name":"wait","description":"Wait a few seconds for something to load.",
  "input_schema":{"type":"object","properties":{"seconds":{"type":"number"}},"required":["seconds"]}}
]"""

private const val USE_PC_JSON = """{"name":"use_pc",
 "description":"Have Sky on the user's linked Windows PC do something on the computer (Photoshop, Illustrator, After Effects, files, PC apps). Describe the whole task in plain words. Waits for the PC to finish and returns its answer.",
 "input_schema":{"type":"object","properties":{"task":{"type":"string"}},"required":["task"]}}"""

/** Talks to Claude and carries out what it decides, one step at a time. */
class Agent(
    private val svc: SkyService,
    private val ui: Bubble,
    private val key: String,
    private val autopilot: Boolean,
    private val remote: Boolean,
) {
    @Volatile var stop = false
    private var changed = false
    private val opened = mutableSetOf<String>()   // apps opened during this task
    // Same scale for the screen list, screenshots and taps, set once from the screen size.
    private var scale = svc.getSystemService(android.view.WindowManager::class.java)
        .maximumWindowMetrics.bounds.let { b ->
            val longest = max(b.width(), b.height())
            if (longest > MAX_EDGE) longest.toFloat() / MAX_EDGE else 1f
        }
    private val link = svc.link
    private var model = if (Prefs.of(svc).getBoolean(Prefs.SMART, false)) SMART_MODEL else FAST_MODEL
    private var maxTokens = 800
    private val tools = JSONArray(TOOLS_JSON).also {
        if (!remote && link != null) it.put(JSONObject(USE_PC_JSON))
    }
    private val cachedTools = JSONArray(tools.toString()).also {
        it.getJSONObject(it.length() - 1).put("cache_control", JSONObject().put("type", "ephemeral"))
    }

    private fun screenText(): String = try {
        "SCREEN " + svc.readScreen(scale, 6000)
    } catch (_: Exception) { "SCREEN: (couldn't read it)" }

    /** Wait until the screen stops changing (usually 0.2-0.6 s), then read it. */
    private fun settledScreen(): String {
        Thread.sleep(150)
        var prev = screenText()
        for (i in 0 until 8) {
            Thread.sleep(150)
            val cur = screenText()
            if (cur == prev) return cur
            prev = cur
        }
        return prev
    }

    fun run(request: String): Pair<String, Boolean> {
        // Betting research needs careful maths: use the smarter model with room to explain.
        if (Regex("parlay|\\bodds\\b|\\bbets?\\b|betting|spread|moneyline|over.?under|polymarket|kalshi|sportsbook|\\bcombo",
                RegexOption.IGNORE_CASE).containsMatchIn(request)) {
            model = SMART_MODEL; maxTokens = 2000
        }
        var last = ""
        Prefs.of(svc).edit().remove(Prefs.LAST_ERROR).apply()
        return try {
            val messages = JSONArray()
            val first = JSONArray()
                .put(JSONObject().put("type", "text").put("text",
                    recentContext() + request +
                    "\n\n(Open right now: ${svc.currentApp()}." +
                    (if (Unlock.needed(svc)) "" else "\n" + screenText()) +
                    (if (Unlock.needed(svc)) " THE PHONE IS LOCKED or the screen is off. Things that don't need " +
                        "the screen (look_up, reminders, calendar, routine, watch_messages, memory, use_pc) work as is. " +
                        "If the request needs apps or the screen, call unlock_phone first, then carry on." else "") +
                    ")"))
            messages.put(JSONObject().put("role", "user").put("content", first))
            var system = SYSTEM + "\n" + (if (autopilot) RULE_AUTOPILOT else RULE_CAREFUL)
            val notes = savedNotes()
            if (notes.length() > 0) {
                system += "\nThings the user asked you to remember:"
                for (i in 0 until notes.length()) system += "\n- " + notes.getString(i)
            }
            system += "\nIf the user says \"remember ...\", use the remember tool."
            system += "\nRight now it is " + java.time.ZonedDateTime.now().format(
                java.time.format.DateTimeFormatter.ofPattern("EEEE, MMMM d, yyyy, h:mm a")) + "."
            if (remote) system += "\nThis request came from the user's PC, so they may not be " +
                "looking at the phone. Finish it here and reply with a short summary."
            else if (link != null) system += "\nThe user's Windows PC is linked. When they ask for " +
                "something on their PC (Photoshop, After Effects, files on the computer, Discord " +
                "on the PC), use use_pc."
            var finished = false
            val limit = System.currentTimeMillis() + 150_000   // give up after 2.5 minutes
            val seen = HashMap<String, Int>()
            for (step in 0 until MAX_STEPS) {
                if (stop) return Pair("Stopped.", false)
                if (System.currentTimeMillis() > limit)
                    return Pair("That was taking too long, so I stopped. Try asking a different way.", false)
                ui.setStatus("Thinking")
                val resp = call(system, messages)
                val raw = resp.getJSONArray("content")
                // Empty text pieces get rejected if sent back to Claude (the "error 400"), so drop them.
                val content = JSONArray()
                for (i in 0 until raw.length()) {
                    val blk = raw.getJSONObject(i)
                    if (blk.optString("type") == "text" && blk.optString("text").isBlank()) continue
                    // Thinking notes are locked to the exact conversation they were written in.
                    // Sky trims old screenshots later, which breaks that lock (the error 400),
                    // so leave them out of the history. Claude doesn't need them back.
                    if (blk.optString("type") == "thinking" || blk.optString("type") == "redacted_thinking") continue
                    content.put(blk)
                }
                if (content.length() == 0) {
                    finished = true
                    break
                }
                messages.put(JSONObject().put("role", "assistant").put("content", content))
                val results = JSONArray()
                changed = false
                for (i in 0 until content.length()) {
                    val block = content.getJSONObject(i)
                    when (block.optString("type")) {
                        "text" -> block.optString("text").trim().let { if (it.isNotEmpty()) last = it }
                        "tool_use" -> {
                            val r = doTool(block)
                            // Stuck doing the same step over and over? Warn, then give up.
                            val nm = block.optString("name")
                            val sig = nm + block.optJSONObject("input")?.toString()
                            val n = (seen[sig] ?: 0) + 1
                            seen[sig] = n
                            if (nm !in setOf("screenshot", "read_screen", "wait", "swipe")) {
                                if (n >= 5) return Pair("I kept getting stuck on the same step, so I stopped.", false)
                                if (n == 3) {
                                    val parts = r.optJSONArray("content") ?: JSONArray().put(
                                        JSONObject().put("type", "text").put("text", r.optString("content")))
                                    parts.put(JSONObject().put("type", "text").put("text",
                                        "You've done this exact step 3 times and it isn't working. Stop " +
                                        "repeating it: try another way once, or tell the user in one short " +
                                        "sentence what's in the way."))
                                    r.put("content", parts)
                                }
                            }
                            results.put(r)
                        }
                    }
                }
                if (changed && results.length() > 0 && !stop) {
                    // One look at the screen after the whole batch, as text (much faster than a picture).
                    val lastResult = results.getJSONObject(results.length() - 1)
                    val parts = lastResult.optJSONArray("content")
                        ?: JSONArray().put(JSONObject().put("type", "text")
                            .put("text", lastResult.optString("content", "Done.")))
                    val screen = settledScreen()
                    if (screen.lines().size < 4) {
                        parts.put(JSONObject().put("type", "text").put("text", "Screen now (picture):"))
                        parts.put(shot())
                    } else parts.put(JSONObject().put("type", "text").put("text", screen))
                    lastResult.put("content", parts)
                }
                if (resp.optString("stop_reason") != "tool_use") {
                    finished = true
                    break
                }
                messages.put(JSONObject().put("role", "user").put("content", results))
                prune(messages)
            }
            if (stop) Pair("Stopped.", false)
            else if (!finished) Pair("I hit my step limit. Ask again to keep going.", false)
            else Pair(last.ifEmpty { "Done." }, true).also { saveHistory(request, it.first) }
        } catch (e: Exception) {
            val full = e.message ?: e.toString()
            val prefs = Prefs.of(svc)
            if (prefs.getString(Prefs.LAST_ERROR, "").orEmpty().isBlank()) {
                prefs.edit().putString(Prefs.LAST_ERROR,
                    "${java.util.Date()}\n${e.javaClass.simpleName}: ${full.take(3000)}").apply()
            }
            // Say something short out loud; the details are kept in the Sky app.
            val short = when {
                full.contains("API key", true) -> "Your API key didn't work. Open the Sky app and paste it again."
                full.contains("out of credit", true) -> "Your Anthropic account is out of credit."
                full.contains("internet", true) -> "I couldn't reach Claude. Check your internet."
                else -> "Sorry, that didn't work. Open the Sky app to see why."
            }
            Pair(short, false)
        }
    }

    /** Ask Claude, retrying on busy/temporary errors so one hiccup doesn't fail the task. */
    private fun call(system: String, messages: JSONArray): JSONObject {
        var wait = 2000L
        repeat(4) { attempt ->
            try {
                return callOnce(system, messages)
            } catch (e: ApiError) {
                val temporary = e.code == 429 || e.code >= 500
                if (!temporary || attempt == 3 || stop) throw RuntimeException(e.message)
                Thread.sleep(wait)
                wait *= 2
            } catch (e: java.io.IOException) {
                if (attempt == 3 || stop) throw RuntimeException("I couldn't reach Claude. Check your internet.")
                Thread.sleep(wait)
                wait *= 2
            }
        }
        throw RuntimeException("Claude couldn't answer.")
    }

    private class ApiError(val code: Int, message: String) : Exception(message)

    private fun callOnce(system: String, messages: JSONArray): JSONObject {
        val conn = URL("https://api.anthropic.com/v1/messages").openConnection() as HttpURLConnection
        try {
            conn.requestMethod = "POST"
            conn.doOutput = true
            conn.connectTimeout = 30000
            conn.readTimeout = 120000
            conn.setRequestProperty("content-type", "application/json")
            conn.setRequestProperty("x-api-key", Prefs.cleanKey(key))
            conn.setRequestProperty("anthropic-version", "2023-06-01")
            val body = JSONObject()
                .put("model", model)
                .put("max_tokens", maxTokens)
                .put("system", JSONArray().put(JSONObject().put("type", "text").put("text", system)
                    .put("cache_control", JSONObject().put("type", "ephemeral"))))
                .put("tools", cachedTools)
                .put("messages", messages)
            conn.outputStream.use { it.write(body.toString().toByteArray()) }
            val code = conn.responseCode
            val text = (if (code in 200..299) conn.inputStream else conn.errorStream)
                ?.bufferedReader()?.use { it.readText() }.orEmpty()
            if (code == 401 || code == 403) {
                val k = Prefs.cleanKey(key)
                Prefs.of(svc).edit().putString(Prefs.LAST_ERROR,
                    "${java.util.Date()}\nHTTP $code: key ${k.take(10)}\u2026${k.takeLast(4)} " +
                    "(${k.length} chars)\n${text.take(1500)}").apply()
                throw RuntimeException("Your API key didn't work. Open the Sky app and paste it again.")
            }
            if (code !in 200..299) {
                val reason = try {
                    JSONObject(text).getJSONObject("error").optString("message")
                } catch (_: Exception) { "" }
                val friendly = when {
                    reason.contains("credit balance", true) ->
                        "Your Anthropic account is out of credit. Add some in the console's Billing page."
                    reason.isNotBlank() -> "Claude couldn't answer: $reason"
                    else -> "Claude couldn't answer (error $code)."
                }
                Prefs.of(svc).edit().putString(Prefs.LAST_ERROR,
                    "${java.util.Date()}\nHTTP $code ($model)\n${text.take(3000)}").apply()
                throw ApiError(code, friendly)
            }
            return JSONObject(text)
        } finally {
            conn.disconnect()
        }
    }

    private fun shot(): JSONObject {
        val bmp = ui.hidden { svc.capture() }
            ?: return JSONObject().put("type", "text")
                .put("text", "(Couldn't take a screenshot. Use read_screen to see what's on screen.)")
        val longest = max(bmp.width, bmp.height)
        scale = if (longest > MAX_EDGE) longest.toFloat() / MAX_EDGE else 1f
        val small = if (scale > 1f) Bitmap.createScaledBitmap(
            bmp, (bmp.width / scale).roundToInt(), (bmp.height / scale).roundToInt(), true) else bmp
        val out = ByteArrayOutputStream()
        small.compress(Bitmap.CompressFormat.JPEG, 70, out)
        val data = Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP)
        return JSONObject().put("type", "image").put("source", JSONObject()
            .put("type", "base64").put("media_type", "image/jpeg").put("data", data))
    }

    private fun doTool(block: JSONObject): JSONObject {
        val name = block.getString("name")
        val a = block.optJSONObject("input") ?: JSONObject()
        val out = JSONObject().put("type", "tool_result").put("tool_use_id", block.getString("id"))
        if (stop) return out.put("content", "The user pressed Stop.")
        fun at(k: String) = a.getDouble(k).toFloat() * scale

        ui.setStatus(when (name) {
            "screenshot" -> "Looking at your screen"
            "read_screen" -> "Reading the screen"
            "tap" -> "Tapping"
            "long_press" -> "Pressing"
            "swipe" -> "Scrolling"
            "type_text" -> "Typing"
            "press" -> "Pressing ${a.optString("key")}"
            "open_app" -> "Opening ${a.optString("name")}"
            "wait" -> "Waiting"
            "unlock_phone" -> "Waiting for you to unlock"
            "use_pc" -> "Asking your PC"
            "look_up" -> "Looking it up"
            "find_odds" -> "Checking the odds"
            "tap_text" -> "Tapping"
            "confirm_payment" -> "Checking with you"
            "send_email" -> "Sending email"
            "add_event", "read_calendar" -> "Checking your calendar"
            else -> "Working"
        })

        var note = "Done."
        try {
            when (name) {
                "read_screen" -> return out.put("content", svc.readScreen(scale))
                "tap" -> if (!ui.hidden { svc.tap(at("x"), at("y")) }) note = "The tap didn't go through."
                "long_press" -> ui.hidden { svc.longPress(at("x"), at("y")) }
                "swipe" -> ui.hidden {
                    svc.swipe(at("x1"), at("y1"), at("x2"), at("y2"), a.optLong("duration_ms", 350))
                }
                "type_text" -> note = if (svc.typeText(a.getString("text"), a.optBoolean("replace", false)))
                    "Typed." else "No text box is selected. Tap the text box first, then type."
                "press" -> note = svc.press(a.getString("key"))
                "open_app" -> {
                    val app = a.getString("name").trim().lowercase()
                    if (app in opened) {
                        return out.put("content", "You already opened $app in this task and it's still " +
                            "open. Don't open it again (that makes it close and restart). Work in it, " +
                            "or say what's wrong.")
                    }
                    opened.add(app)
                    val before = svc.currentApp()
                    note = svc.openApp(a.getString("name"))
                    // Wait only until the app is actually up (instead of a fixed second).
                    for (i in 0 until 25) {
                        Thread.sleep(80)
                        if (svc.currentApp() != before) break
                    }
                    Thread.sleep(250)
                }
                "wait" -> Thread.sleep((a.optDouble("seconds", 1.0).coerceIn(0.0, 10.0) * 1000).toLong())
                "remember" -> {
                    val n = savedNotes().put(a.getString("fact").take(300))
                    while (n.length() > 40) n.remove(0)
                    Prefs.of(svc).edit().putString(Prefs.NOTES, n.toString()).apply()
                    return out.put("content", "Saved.")
                }
                "forget" -> {
                    val words = a.getString("words").lowercase()
                    val old = savedNotes()
                    val kept = JSONArray()
                    for (i in 0 until old.length()) {
                        if (!old.getString(i).lowercase().contains(words)) kept.put(old.getString(i))
                    }
                    Prefs.of(svc).edit().putString(Prefs.NOTES, kept.toString()).apply()
                    return out.put("content", "Removed ${old.length() - kept.length()} saved facts.")
                }
                "tap_text" -> {
                    val label = a.getString("label")
                    note = if (ui.hidden { svc.tapText(label) }) "Tapped \"$label\"."
                           else "Couldn't find \"$label\" on screen. Use read_screen or a screenshot."
                }
                "confirm_payment" -> return out.put("content",
                    if (svc.confirmPayment("Sending ${a.optString("amount")} to ${a.optString("recipient")}"))
                        "The user didn't cancel. Go ahead and finish the payment."
                    else "The user CANCELLED. Do not send the money. Stop and say it was cancelled.")
                "send_email" -> note = svc.sendEmail(a.getString("to"),
                    a.optString("subject"), a.optString("body"))
                "add_event" -> return out.put("content", svc.addEvent(a.getString("title"),
                    a.getString("start"), a.optString("end").ifBlank { null },
                    a.optString("location").ifBlank { null }, a.optString("notes").ifBlank { null }))
                "read_calendar" -> return out.put("content", svc.readCalendar(a.optInt("days", 1)))
                "set_routine" -> {
                    val items = a.optJSONArray("items")?.let { arr -> (0 until arr.length()).map { arr.getString(it) } }
                    Routine.save(svc, a.optString("time").ifBlank { null }, items, a.optString("days").ifBlank { null })
                    return out.put("content", "Saved. Sky will read it every day at ${Routine.time(svc)}: " +
                        Routine.items(svc).joinToString(", "))
                }
                "set_voice" -> {
                    val p = Voices.find(a.getString("voice"))
                        ?: return out.put("content", "No voice called that. Choices: " + Voices.ALL.joinToString { it.name })
                    Voices.choose(svc, p)
                    SkyService.instance?.bubbleView?.useVoice()
                    return out.put("content", "Switched to ${p.name}. (She already said hello; just say Done.)")
                }
                "look_up" -> return out.put("content", Web.lookUp(svc, a.getString("question")))
                "find_odds" -> return out.put("content", Web.odds(svc, a.getString("question")))
                "save_parlay" -> return out.put("content", Parlay.save(svc, a.getString("legs")))
                "get_saved_parlay" -> return out.put("content", Parlay.saved(svc))
                "watch_parlay" -> return out.put("content", Parlay.watch(svc, a.optInt("hours", 6)))
                "stop_watching_parlay" -> return out.put("content", Parlay.stop(svc))
                "unlock_phone" -> return out.put("content",
                    if (Unlock.ask(svc, { ui.announce(it) })) "Unlocked. " + settledScreen()
                    else "The phone wasn't unlocked. Tell the user in one short sentence that you need " +
                        "it unlocked for this.")
                "watch_messages" -> return out.put("content", Watch.add(svc, Watch.Rule(
                    a.getString("who"), a.optString("app"), a.optString("action", "read"), a.optString("style"))))
                "stop_watching" -> return out.put("content", Watch.remove(svc, a.getString("who")))
                "add_to_routine" -> {
                    val d = try { java.time.LocalDate.parse(a.getString("date")) }
                            catch (_: Exception) { java.time.LocalDate.now().plusDays(1) }
                    Routine.addExtra(svc, d, a.getString("item"))
                    return out.put("content", "Added \"${a.getString("item")}\" to the routine for $d.")
                }
                "set_reminder" -> {
                    val at = try {
                        java.time.LocalDateTime.parse(a.getString("at"))
                            .atZone(java.time.ZoneId.systemDefault()).toInstant().toEpochMilli()
                    } catch (_: Exception) { return out.put("content", "Couldn't read the time. Use 2026-12-17T19:00.") }
                    return out.put("content", Reminders.add(svc, a.getString("text"), at,
                        a.optInt("minutes_before", 0), a.optString("repeat", "none").ifBlank { "none" }))
                }
                "list_reminders" -> return out.put("content", Reminders.list(svc))
                "cancel_reminder" -> return out.put("content", Reminders.cancel(svc, a.getString("words")))
                "use_pc" -> {
                    val answer = link?.ask(a.getString("task")) { stop }
                    note = if (answer != null) "Your PC says: $answer"
                           else "Your PC didn't answer. Sky needs to be running on the PC."
                }
            }
        } catch (e: Exception) {
            note = "That didn't work: ${e.message}"
        }
        if (name == "screenshot") return out.put("content", JSONArray().put(shot()))
        if (name in SCREEN_TOOLS) changed = true
        return out.put("content", JSONArray().put(JSONObject().put("type", "text").put("text", note)))
    }

    private fun savedNotes(): JSONArray = try {
        JSONArray(Prefs.of(svc).getString(Prefs.NOTES, "[]"))
    } catch (_: Exception) { JSONArray() }

    /** The last few requests from the past 15 minutes, so follow-ups like "send that to Jake too" work. */
    private fun recentContext(): String {
        val h = try { JSONArray(Prefs.of(svc).getString(Prefs.HISTORY, "[]")) } catch (_: Exception) { JSONArray() }
        val cutoff = System.currentTimeMillis() - 15 * 60_000
        val sb = StringBuilder()
        for (i in 0 until h.length()) {
            val e = h.getJSONObject(i)
            if (e.optLong("t") < cutoff) continue
            sb.append("User: ").append(e.optString("q")).append("\nYou: ").append(e.optString("a")).append("\n")
        }
        return if (sb.isEmpty()) "" else "Earlier just now (for context, already done):\n$sb\nNew request: "
    }

    private fun saveHistory(q: String, a: String) {
        val h = try { JSONArray(Prefs.of(svc).getString(Prefs.HISTORY, "[]")) } catch (_: Exception) { JSONArray() }
        h.put(JSONObject().put("q", q.take(400)).put("a", a.take(400)).put("t", System.currentTimeMillis()))
        while (h.length() > 3) h.remove(0)
        Prefs.of(svc).edit().putString(Prefs.HISTORY, h.toString()).apply()
    }

    /** Drop older screenshots and screen lists so each request stays small and quick. */
    private fun prune(messages: JSONArray) {
        var lists = 0
        for (i in messages.length() - 1 downTo 1) {
            val inner = messages.getJSONObject(i).optJSONArray("content") ?: continue
            for (j in 0 until inner.length()) {
                val parts = inner.optJSONObject(j)?.optJSONArray("content") ?: continue
                for (k in 0 until parts.length()) {
                    val p = parts.optJSONObject(k) ?: continue
                    if (p.optString("type") == "text" && p.optString("text").startsWith("SCREEN ")) {
                        lists++
                        if (lists > 2) parts.put(k, JSONObject().put("type", "text").put("text", "[older screen list removed]"))
                    }
                }
            }
        }
        var seen = 0
        val removed = { JSONObject().put("type", "text").put("text", "[older screenshot removed]") }
        for (i in messages.length() - 1 downTo 0) {
            val msg = messages.getJSONObject(i)
            if (msg.optString("role") != "user") continue
            val content = msg.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val part = content.optJSONObject(j) ?: continue
                val inner = part.optJSONArray("content")
                if (inner != null) {
                    for (k in 0 until inner.length()) {
                        if (inner.optJSONObject(k)?.optString("type") == "image") {
                            seen++
                            if (seen > KEEP_IMAGES) inner.put(k, removed())
                        }
                    }
                } else if (part.optString("type") == "image") {
                    seen++
                    if (seen > KEEP_IMAGES) content.put(j, removed())
                }
            }
        }
    }
}
