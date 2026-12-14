package com.example.tools

import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject

/**
 * Single source of truth for Gemini Function Calling schemas shared across:
 * - Gemini Live WebSocket (`LiveSessionManager`)
 * - Gemini REST Chat & Voice Fallback (`GeminiTextClient` + `RafelConversationManager`)
 *
 * Guarantees schema parity between declarations, `ToolRegistry`, `ToolSafetyGate`, and `ToolExecutionEngine`.
 */
object RafelToolDeclarations {

    val allDeclarationsList: List<JsonObject> by lazy { buildDeclarations(includeEmergencySos = true) }
    val restSafeDeclarationsList: List<JsonObject> by lazy { buildDeclarations(includeEmergencySos = false) }

    val liveToolsJson: JsonObject by lazy {
        buildJsonObject {
            putJsonArray("functionDeclarations") {
                allDeclarationsList.forEach { add(it) }
            }
        }
    }

    val restSafeToolsJson: JsonObject by lazy {
        buildJsonObject {
            putJsonArray("functionDeclarations") {
                restSafeDeclarationsList.forEach { add(it) }
            }
        }
    }

    fun declaredToolNames(includeEmergencySos: Boolean = true): Set<String> {
        val src = if (includeEmergencySos) allDeclarationsList else restSafeDeclarationsList
        return src.mapNotNull { it["name"]?.toString()?.trim('"') }.toSet()
    }

    private fun buildDeclarations(includeEmergencySos: Boolean): List<JsonObject> {
        val list = mutableListOf<JsonObject>()

        fun addDecl(obj: JsonObject) {
            val name = obj["name"]?.toString()?.trim('"')
            if (!includeEmergencySos && name == "triggerSos") return
            list.add(obj)
        }

        addDecl(buildJsonObject {
            put("name", "openApp")
            put("description", "Open an installed Android application, such as WhatsApp, Instagram, YouTube, Settings, Phone, Camera, or Calculator. ALWAYS call this tool when the user asks to open/kholo/launch an app.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("appName") {
                        put("type", "STRING")
                        put("description", "The name of the app to launch in English (e.g. 'WhatsApp', 'Instagram', 'YouTube', 'Settings', 'Phone')")
                    }
                    putJsonObject("packageName") {
                        put("type", "STRING")
                        put("description", "Optional Android package name (e.g. 'com.whatsapp'). Omit if unsure.")
                    }
                }
                putJsonArray("required") { add("appName") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "searchContacts")
            put("description", "Search device contacts by name (Hindi, Hinglish, or English) or phone digits and show matching contact details. Never invent numbers.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("query") {
                        put("type", "STRING")
                        put("description", "Contact name or partial phone number to look up")
                    }
                }
                putJsonArray("required") { add("query") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "searchAndCallContact")
            put("description", "Search for a contact name on the device and call them. Can open dialer or use a specific SIM card.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("contactName") {
                        put("type", "STRING")
                        put("description", "The EXACT name of the contact as spoken by the user.")
                    }
                    putJsonObject("recipient") {
                        put("type", "STRING")
                        put("description", "Optional recipient name or phone number.")
                    }
                    putJsonObject("phoneNumber") {
                        put("type", "STRING")
                        put("description", "Optional phone number or digits.")
                    }
                    putJsonObject("useDialer") {
                        put("type", "BOOLEAN")
                        put("description", "Set to true if user wants to see number on dial pad before calling")
                    }
                    putJsonObject("simSlot") {
                        put("type", "INTEGER")
                        put("description", "1 for SIM 1, 2 for SIM 2 if specified.")
                    }
                    putJsonObject("confirmed") {
                        put("type", "BOOLEAN")
                        put("description", "Set to true ONLY if user already confirmed placing this call.")
                    }
                }
                putJsonArray("required") { add("contactName") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "sendWhatsAppMessage")
            put("description", "Open a WhatsApp chat or send a WhatsApp message to a specific contact.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("contactName") {
                        put("type", "STRING")
                        put("description", "The EXACT name of the contact as spoken by the user.")
                    }
                    putJsonObject("message") {
                        put("type", "STRING")
                        put("description", "Optional text message. Omit or leave empty to just open the chat.")
                    }
                    putJsonObject("sendNow") {
                        put("type", "BOOLEAN")
                        put("description", "Optional. Set true only when the user explicitly commanded sending immediately and Accessibility auto-send is available.")
                    }
                    putJsonObject("confirmed") {
                        put("type", "BOOLEAN")
                        put("description", "Set to true ONLY if user already confirmed sending this message.")
                    }
                }
                putJsonArray("required") { add("contactName") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "composeMessage")
            put("description", "Compose or draft a message across messaging apps (WhatsApp, Instagram, Telegram, Messenger, Signal, SMS).")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("platform") {
                        put("type", "STRING")
                        put("description", "The app platform: 'WhatsApp', 'Instagram', 'Telegram', 'Messenger', 'Signal', or 'SMS'.")
                    }
                    putJsonObject("recipient") {
                        put("type", "STRING")
                        put("description", "Name of the recipient contact.")
                    }
                    putJsonObject("message") {
                        put("type", "STRING")
                        put("description", "The text message content.")
                    }
                }
                putJsonArray("required") { add("platform"); add("recipient"); add("message") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "readRecentMessages")
            put("description", "Read aloud recent incoming message notifications from WhatsApp, Instagram, Telegram, Messenger, Signal, or SMS.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("platform") {
                        put("type", "STRING")
                        put("description", "Optional platform filter (e.g. 'Instagram', 'Telegram', 'WhatsApp', 'Messenger', 'SMS', or omit for all).")
                    }
                    putJsonObject("limit") {
                        put("type", "INTEGER")
                        put("description", "Max number of messages to read (default 3).")
                    }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "explainMessage")
            put("description", "Explain the meaning of the latest read message or specified text in simple terms.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("messageText") {
                        put("type", "STRING")
                        put("description", "Optional text of the message to explain. If omitted, explains the last read message.")
                    }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "clearMessageCache")
            put("description", "Clears temporary message notifications cache.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("scope") {
                        put("type", "STRING")
                        put("description", "Optional scope: 'all' or a specific platform name.")
                    }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "sendGmail")
            put("description", "Draft or send an email.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("recipientEmail") { put("type", "STRING") }
                    putJsonObject("subject") { put("type", "STRING") }
                    putJsonObject("body") { put("type", "STRING") }
                }
                putJsonArray("required") { add("recipientEmail"); add("subject"); add("body") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "searchYouTube")
            put("description", "Search for a query on YouTube app.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("query") { put("type", "STRING") }
                }
                putJsonArray("required") { add("query") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "adjustVolume")
            put("description", "Adjust device volume (up, down, mute, unmute, max).")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("direction") {
                        put("type", "STRING")
                        put("description", "'up', 'down', 'mute', 'unmute', or 'max'")
                    }
                }
                putJsonArray("required") { add("direction") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "setVolumePercent")
            put("description", "Set device volume to a percentage (0 to 100).")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("percent") {
                        put("type", "INTEGER")
                        put("description", "Volume percentage (0-100)")
                    }
                }
                putJsonArray("required") { add("percent") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "getSimCardInfo")
            put("description", "Check active SIM cards information.")
        })

        addDecl(buildJsonObject {
            put("name", "openQuickSettings")
            put("description", "Pull down quick settings toggle panel.")
        })

        addDecl(buildJsonObject {
            put("name", "clickTextOnScreen")
            put("description", "Tap on any visible text on the active screen.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("text") {
                        put("type", "STRING")
                        put("description", "Text to tap on screen")
                    }
                }
                putJsonArray("required") { add("text") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "performAccessibilityAction")
            put("description", "Perform an accessibility UI action, Tap-by-Number screen indexing, text typing, or navigation: 'click', 'show_numbers', 'hide_numbers', 'tap_number', 'type_text', 'back', 'home', 'recents', 'notifications', 'quick_settings', 'scroll_up', 'scroll_down', 'scroll_left', or 'scroll_right'.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("actionType") {
                        put("type", "STRING")
                        put("description", "One of: click, show_numbers, hide_numbers, tap_number, type_text, back, home, recents, notifications, quick_settings, scroll_up, scroll_down, scroll_left, scroll_right")
                    }
                    putJsonObject("targetText") {
                        put("type", "STRING")
                        put("description", "Visible text to tap (for 'click') or text to type into a field (for 'type_text' or 'tap_number')")
                    }
                    putJsonObject("elementNumber") {
                        put("type", "INTEGER")
                        put("description", "1-based badge number from 'show_numbers' overlay to tap (for 'tap_number') or focus before typing (for 'type_text')")
                    }
                }
                putJsonArray("required") { add("actionType") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "openNotificationPanel")
            put("description", "Pull down notification drawer.")
        })

        addDecl(buildJsonObject {
            put("name", "toggleTorch")
            put("description", "Turn flashlight on, off, or toggle it.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("state") {
                        put("type", "STRING")
                        put("description", "'on', 'off', or 'toggle'")
                    }
                }
                putJsonArray("required") { add("state") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "setBrightness")
            put("description", "Set screen brightness (0 to 100).")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("level") {
                        put("type", "INTEGER")
                        put("description", "0 to 100")
                    }
                }
                putJsonArray("required") { add("level") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "sendSms")
            put("description", "Send an SMS message to a contact or phone number. Requires confirmation for safety.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("contactName") {
                        put("type", "STRING")
                        put("description", "Contact name or phone number")
                    }
                    putJsonObject("message") {
                        put("type", "STRING")
                        put("description", "SMS text message content")
                    }
                    putJsonObject("confirmed") {
                        put("type", "BOOLEAN")
                        put("description", "Set to true if user already confirmed sending this SMS")
                    }
                }
                putJsonArray("required") { add("contactName"); add("message") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "openCamera")
            put("description", "Launch the device camera.")
        })

        addDecl(buildJsonObject {
            put("name", "openGallery")
            put("description", "Show user photos or open gallery/files.")
        })

        addDecl(buildJsonObject {
            put("name", "getCurrentLocation")
            put("description", "Get the user's current GPS location and address (Where am I).")
        })

        addDecl(buildJsonObject {
            put("name", "openMaps")
            put("description", "Open Google Maps navigation to a specific destination.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("destination") {
                        put("type", "STRING")
                        put("description", "Place, address, or landmark")
                    }
                }
                putJsonArray("required") { add("destination") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "openSettings")
            put("description", "Open specific device settings, e.g. 'wifi', 'bluetooth', 'display', 'sound', 'battery', 'notifications', 'accessibility', 'main'.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("type") {
                        put("type", "STRING")
                        put("description", "Setting section: 'wifi', 'bluetooth', 'display', 'sound', 'battery', 'notifications', 'accessibility', or 'main'")
                    }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "addCalendarEvent")
            put("description", "Schedule or add an event to the calendar.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("title") {
                        put("type", "STRING")
                        put("description", "Event title")
                    }
                    putJsonObject("description") {
                        put("type", "STRING")
                        put("description", "Event description")
                    }
                }
                putJsonArray("required") { add("title") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "confirmPendingAction")
            put("description", "Execute the user-confirmed pending sensitive action (such as placing a phone call or sending an SMS after user says yes/confirm).")
        })

        addDecl(buildJsonObject {
            put("name", "cancelPendingAction")
            put("description", "Cancel the pending sensitive action when user says no/cancel/stop.")
        })

        addDecl(buildJsonObject {
            put("name", "describeScreen")
            put("description", "Capture and visually understand/describe what is currently visible on the phone screen during screen sharing.")
        })

        addDecl(buildJsonObject {
            put("name", "stopScreenShare")
            put("description", "Stop sharing the device screen with Rafel.")
        })

        addDecl(buildJsonObject {
            put("name", "playMedia")
            put("description", "Play media (song, video) by title or query.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("query") {
                        put("type", "STRING")
                        put("description", "Search query")
                    }
                }
                putJsonArray("required") { add("query") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "setAlarm")
            put("description", "Set an alarm at a specific hour (0-23) and minute (0-59), with optional label and weekdays (Calendar.SUNDAY=1 .. Calendar.SATURDAY=7).")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("hour") { put("type", "INTEGER") }
                    putJsonObject("minute") { put("type", "INTEGER") }
                    putJsonObject("label") { put("type", "STRING") }
                    putJsonObject("days") {
                        put("type", "ARRAY")
                        putJsonObject("items") { put("type", "INTEGER") }
                    }
                }
                putJsonArray("required") { add("hour"); add("minute") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "setTimer")
            put("description", "Start a countdown timer for the given duration in seconds, with optional label.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("seconds") { put("type", "INTEGER") }
                    putJsonObject("label") { put("type", "STRING") }
                }
                putJsonArray("required") { add("seconds") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "toggleDeviceSetting")
            put("description", "Toggle or open device settings: 'dnd', 'silent', 'bluetooth', 'wifi', 'hotspot', 'autorotate' with state 'on' or 'off'.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("setting") {
                        put("type", "STRING")
                        put("description", "One of: dnd, silent, bluetooth, wifi, hotspot, autorotate")
                    }
                    putJsonObject("state") {
                        put("type", "STRING")
                        put("description", "'on' or 'off'")
                    }
                }
                putJsonArray("required") { add("setting"); add("state") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "controlMedia")
            put("description", "Control currently playing media playback: 'pause', 'play', 'resume', 'next', 'previous', or 'stop'.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("action") {
                        put("type", "STRING")
                        put("description", "One of: pause, play, resume, next, previous, stop")
                    }
                }
                putJsonArray("required") { add("action") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "getDeviceStatus")
            put("description", "Check device battery level/charging status, storage free space, or network type.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("type") {
                        put("type", "STRING")
                        put("description", "One of: battery, storage, network, or all")
                    }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "saveNote")
            put("description", "Save a quick text note to persistent device memory.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("content") { put("type", "STRING") }
                }
                putJsonArray("required") { add("content") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "getNotes")
            put("description", "Retrieve saved notes, optionally filtered by a search keyword.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("query") { put("type", "STRING") }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "setReminder")
            put("description", "Schedule a timed notification reminder using delayMinutes, triggerAtMillis, or time text (e.g. '10 minutes', '6:30 PM').")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("title") { put("type", "STRING") }
                    putJsonObject("triggerAtMillis") { put("type", "INTEGER") }
                    putJsonObject("delayMinutes") { put("type", "INTEGER") }
                    putJsonObject("time") {
                        put("type", "STRING")
                        put("description", "Optional natural time expression such as '10 minutes' or '18:30'")
                    }
                }
                putJsonArray("required") { add("title") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "readScreenText")
            put("description", "Read visible text currently displayed on the screen via Accessibility (excludes passwords).")
        })

        addDecl(buildJsonObject {
            put("name", "accessibilityGesture")
            put("description", "Perform screen navigation or scroll: 'back', 'home', 'recents', 'scroll_up', 'scroll_down', 'scroll_left', or 'scroll_right'.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("action") {
                        put("type", "STRING")
                        put("description", "One of: back, home, recents, scroll_up, scroll_down, scroll_left, scroll_right")
                    }
                    putJsonObject("confirmed") {
                        put("type", "BOOLEAN")
                        put("description", "Only true if user explicitly confirmed a send tap.")
                    }
                }
                putJsonArray("required") { add("action") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "getRecentCalls")
            put("description", "Read recent incoming, outgoing, or missed calls from call history.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("filter") {
                        put("type", "STRING")
                        put("description", "One of: missed, incoming, outgoing, or all")
                    }
                    putJsonObject("limit") { put("type", "INTEGER") }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "startCameraVision")
            put("description", "Start live camera vision streaming so Rafel can see through the camera.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("mode") {
                        put("type", "STRING")
                        put("description", "Optional mode, e.g. 'live'")
                    }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "stopCameraVision")
            put("description", "Stop live camera vision streaming.")
        })

        addDecl(buildJsonObject {
            put("name", "captureCameraSnapshot")
            put("description", "Capture a single camera frame for visual analysis.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("question") {
                        put("type", "STRING")
                        put("description", "Optional question about what the camera sees.")
                    }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "announceIncomingCall")
            put("description", "Check and announce who is currently calling on the phone.")
        })

        addDecl(buildJsonObject {
            put("name", "handleIncomingCallAction")
            put("description", "Silence or decline an incoming call and optionally send a quick WhatsApp or SMS reply.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("action") {
                        put("type", "STRING")
                        put("description", "One of: silence, decline, reply")
                    }
                    putJsonObject("replyMessage") { put("type", "STRING") }
                    putJsonObject("channel") {
                        put("type", "STRING")
                        put("description", "'whatsapp' or 'sms'")
                    }
                }
                putJsonArray("required") { add("action") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "setDrivingMode")
            put("description", "Enable or disable Driving / Bike hands-free mode.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("enabled") { put("type", "BOOLEAN") }
                }
                putJsonArray("required") { add("enabled") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "runRoutine")
            put("description", "Run a multi-action routine: 'good_night', 'office_mode', 'study_mode', 'driving_mode', or a saved custom routine.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("routineName") { put("type", "STRING") }
                    putJsonObject("destination") { put("type", "STRING") }
                }
                putJsonArray("required") { add("routineName") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "getDailyBriefing")
            put("description", "Get today's morning daily briefing including calendar events, pending reminders, unread messages, and battery/network status.")
        })

        addDecl(buildJsonObject {
            put("name", "deepLinkAction")
            put("description", "Open a specific search or action inside Amazon, Flipkart, Spotify, or Google Maps.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("app") { put("type", "STRING") }
                    putJsonObject("action") { put("type", "STRING") }
                    putJsonObject("query") { put("type", "STRING") }
                }
                putJsonArray("required") { add("app"); add("query") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "readClipboard")
            put("description", "Read the current text stored in the device clipboard.")
        })

        addDecl(buildJsonObject {
            put("name", "writeClipboard")
            put("description", "Copy text to the device clipboard.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("text") { put("type", "STRING") }
                }
                putJsonArray("required") { add("text") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "logExpense")
            put("description", "Log one or more expenses (hisab) with amount, category, and optional note or rawText.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("amount") { put("type", "NUMBER") }
                    putJsonObject("category") { put("type", "STRING") }
                    putJsonObject("note") { put("type", "STRING") }
                    putJsonObject("rawText") { put("type", "STRING") }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "getExpenseSummary")
            put("description", "Get total expenses and category breakdown for period: 'today', 'week', 'month', or 'all'.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("period") { put("type", "STRING") }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "saveUserRule")
            put("description", "Save a persistent custom behavioral rule for Rafel.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("ruleText") { put("type", "STRING") }
                    putJsonObject("category") { put("type", "STRING") }
                }
                putJsonArray("required") { add("ruleText") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "listUserRules")
            put("description", "List all saved custom user behavioral rules.")
        })

        addDecl(buildJsonObject {
            put("name", "deleteUserRule")
            put("description", "Delete a custom user rule by ID or text.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("queryOrId") { put("type", "STRING") }
                }
                putJsonArray("required") { add("queryOrId") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "runMacro")
            put("description", "Execute a multi-step UI automation macro playbook.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("macroName") { put("type", "STRING") }
                }
                putJsonArray("required") { add("macroName") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "scanQrBarcode")
            put("description", "Activate live ML Kit QR and Barcode scanner via the camera.")
        })

        addDecl(buildJsonObject {
            put("name", "flipCamera")
            put("description", "Flip the live camera vision lens between back and front camera.")
        })

        addDecl(buildJsonObject {
            put("name", "playMusicVibe")
            put("description", "Launch curated music vibe playlist: 'chill', 'gym', 'party', 'romantic', 'sad', 'study', or 'favourite'.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("vibe") { put("type", "STRING") }
                }
                putJsonArray("required") { add("vibe") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "showWhiteboard")
            put("description", "Populate the Study Whiteboard with a structured topic title, summary, and step-by-step cards.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("topic") { put("type", "STRING") }
                    putJsonObject("summary") { put("type", "STRING") }
                    putJsonObject("steps") {
                        put("type", "ARRAY")
                        putJsonObject("items") { put("type", "STRING") }
                    }
                }
                putJsonArray("required") { add("topic") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "scheduleDailyTask")
            put("description", "Schedule a daily recurring task, reminder, briefing, or routine at hour (0-23) and minute (0-59).")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("title") { put("type", "STRING") }
                    putJsonObject("hour") { put("type", "INTEGER") }
                    putJsonObject("minute") { put("type", "INTEGER") }
                    putJsonObject("actionType") { put("type", "STRING") }
                    putJsonObject("actionPayload") { put("type", "STRING") }
                }
                putJsonArray("required") { add("title") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "openInBrowser")
            put("description", "Open a URL or web search inside Rafel's built-in In-App Mini Browser.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("url") { put("type", "STRING") }
                }
                putJsonArray("required") { add("url") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "configureAutoReply")
            put("description", "Configure WhatsApp/messaging auto-reply mode: 'off', 'driving', 'busy', or 'custom'.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("mode") { put("type", "STRING") }
                    putJsonObject("customMessage") { put("type", "STRING") }
                    putJsonObject("skipGroups") { put("type", "BOOLEAN") }
                }
                putJsonArray("required") { add("mode") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "summarizeGroupMessages")
            put("description", "Summarize recent unread WhatsApp/messaging group notifications.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("groupName") { put("type", "STRING") }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "triggerSos")
            put("description", "ONLY on explicit emergency SOS user request ('Emergency SOS bhejo', 'Send SOS'): send emergency alert.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("customNote") { put("type", "STRING") }
                }
            }
        })

        addDecl(buildJsonObject {
            put("name", "connectAppViaComposio")
            put("description", "Connect a mobile app to Rafel via Composio OAuth Connect Link.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("appName") { put("type", "STRING") }
                }
                putJsonArray("required") { add("appName") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "listConnectedComposioApps")
            put("description", "List apps currently connected via Composio.")
        })

        addDecl(buildJsonObject {
            put("name", "executeComposioAction")
            put("description", "Execute an action on a Composio connected app.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("appName") { put("type", "STRING") }
                    putJsonObject("toolSlug") { put("type", "STRING") }
                    putJsonObject("argumentsJson") { put("type", "STRING") }
                }
                putJsonArray("required") { add("appName"); add("toolSlug") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "saveMemory")
            put("description", "Save an explicit user fact, preference, or personal memory requested by the user.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("fact") { put("type", "STRING") }
                    putJsonObject("key") { put("type", "STRING") }
                    putJsonObject("category") { put("type", "STRING") }
                }
                putJsonArray("required") { add("fact") }
            }
        })

        addDecl(buildJsonObject {
            put("name", "recallMemory")
            put("description", "Recall saved user memories or past conversation history.")
            putJsonObject("parameters") {
                put("type", "OBJECT")
                putJsonObject("properties") {
                    putJsonObject("query") { put("type", "STRING") }
                    putJsonObject("timePeriod") { put("type", "STRING") }
                }
            }
        })

        return list
    }
}
