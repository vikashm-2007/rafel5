# RAFEL — Real-Time Multilingual Android AI Assistant

[![Android SDK](https://img.shields.io/badge/Android-SDK%2024--36.1-3DDC84?logo=android&logoColor=white)](https://developer.android.com)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.2.10-7F52FF?logo=kotlin&logoColor=white)](https://kotlinlang.org)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Material%203-4285F4?logo=jetpackcompose&logoColor=white)](https://developer.android.com/jetpack/compose)
[![AGP](https://img.shields.io/badge/AGP-9.1.1-green)](https://developer.android.com/build)
[![Build APK](https://img.shields.io/github/actions/workflow/status/OWNER/REPO/build-apk.yml?label=Build%20APK)](.github/workflows/build-apk.yml)

**RAFEL** (`com.aistudio.rafel.qmxkzv`, v1.0.2) is a full-featured, hands-free Android personal AI voice and chat assistant built with **Kotlin** and **Jetpack Compose (Material 3)**. Powered by **Gemini Live (WebSocket)** and **Gemini REST**, RAFEL understands natural **Hindi, Hinglish, and English** commands to control your phone, automate UI interactions with Tap-by-Number accessibility overlays, manage messages and calls, analyze camera/screen visuals, track expenses, notes, reminders, and connect third-party apps via Composio.

---

## Table of Contents

- [Key Features](#key-features)
- [3-Step Onboarding Flow](#3-step-onboarding-flow)
- [System Architecture](#system-architecture)
- [73 Canonical Tools & Hands-Free Capabilities](#73-canonical-tools--hands-free-capabilities)
- [31 Tracked Capabilities (Self-Awareness Engine)](#31-tracked-capabilities-self-awareness-engine)
- [Database Schema (Room)](#database-schema-room)
- [Security, Safety & Privacy](#security-safety--privacy)
- [Permissions Overview](#permissions-overview)
- [Project Structure](#project-structure)
- [Setup & Build Instructions](#setup--build-instructions)
- [Testing](#testing)
- [GitHub Actions CI/CD](#github-actions-cicd)

---

## Key Features

- **Real-Time Gemini Live Voice (`LiveSessionManager`)**:
  - Bidirectional WebSocket streaming (`16kHz` PCM mic capture + `24kHz` audio playback).
  - Instant voice barge-in (`VoiceActivityDetector`), server-side VAD, automatic model failover, and minimal-setup recovery.
  - Built-in speech-to-text & safety-net local intent fallback when the live model skips a function call.
- **Unified Chat & Voice Fallback (`RafelConversationManager`, `VoiceFallbackOrchestrator`)**:
  - Automatic `STT → Gemini REST → Android TTS` pipeline when Gemini Live WebSocket is offline or unavailable.
  - Shared schema (`RafelToolDeclarations`), unified safety gate, and structured tool feedback across Chat, Voice Fallback, and Live Voice.
- **Hands-Free "Tap by Number" & Accessibility Automation (`RafelAccessibilityService`)**:
  - Displays numbered overlay pills (`1, 2, 3...`, editable fields marked with `✎`) over any Android app using a standalone pass-through `TYPE_ACCESSIBILITY_OVERLAY` window.
  - Voice/text commands in Hindi, Hinglish, and English: *"numbers dikhao"*, *"number 3 dabao"*, *"number 2 par hello likho"*, *"numbers hatao"*, *"scroll down"*, *"बाएं स्वाइप करो"*, *"read screen text"*.
  - Hardware-verified actions and smart target window resolution that skips RAFEL's own overlay.
- **Floating Orb & Edge Lighting (`FloatingOverlayManager`, `RafelFloatingService`)**:
  - Draggable cybernetic floating assistant bubble over other apps with live voice reactivity.
  - Expandable voice card with live tool status pill, inline pending-action confirmation banner (`Confirm / Cancel / Always Allow`), and quick `# Numbers`, `Back`, `Home`, `Scroll` controls.
  - Customizable glowing screen edge borders reacting to `IDLE`, `LISTENING`, `WAITING_FOR_AI`, `AI_SPEAKING`, and `MIC_OFF`.
- **Wake Word & Default Android Digital Assistant**:
  - Standby **"Hey Rafel"** wake-word detection (`WakeWordDetector`).
  - Registered as an Android `VoiceInteractionService` supporting `ASSIST` and `VOICE_COMMAND` system triggers (`RafelAssistActivity`).
- **Multimodal Vision & Screen Understanding**:
  - **Camera Vision (`CameraVisionManager`)**: Live CameraX streaming, snapshot Q&A with Gemini Vision, front/back lens flip, and on-device **ML Kit QR & Barcode Scanner**.
  - **Screen Share (`ScreenCaptureManager`)**: Interactive `MediaProjection` screen capture with explicit user consent for on-screen visual analysis.
- **Multilingual Messaging, Calling & Smart Auto-Reply**:
  - Contact lookup (phonetic + cross-script Hindi/Hinglish/English matching), dialer/direct calling, incoming caller announcements (`IncomingCallManager`), and call history queries.
  - WhatsApp & WhatsApp Business integration (draft preparation + opt-in verified auto-send), SMS, Gmail drafts, and multi-platform message composing (Instagram, Telegram, Messenger, Signal).
  - Notification reader (`RafelNotificationListenerService`), group chat digest summaries, and Driving/Busy auto-reply rules.
- **Productivity, Memory & Automation**:
  - On-device persistent memory (`MemoryManager`), custom behavioral rules (`UserRuleManager`), notes, timed reminders (`ReminderReceiver`), daily recurring tasks (`TaskAlarmReceiver`), expense tracker (`ExpenseTracker`), multi-step routines (`RoutineEngine`), UI macros (`MacroEngine`), morning daily briefings, **Study Whiteboard**, curated **Music Vibes**, and an **In-App Mini Browser** (`BrowserActivity`).
  - **Connected Apps via Composio (`ComposioManager`)**: Optional OAuth app integrations (YouTube, Gmail, GitHub, Spotify, Slack, Notion, etc.).

---

## 3-Step Onboarding Flow

On first launch (`setup_completed == false` in `RafelPrefs`), RAFEL opens `SetupFlowScreen` with a dark-and-gold Material 3 onboarding wizard (`Brain → Phone → Active`):

| Step | Title | What It Configures |
| :--- | :--- | :--- |
| **1. Brain** | Connect Gemini API Key | 4-step Hinglish guide, animated **"Free key lo / Get Free Key"** button opening `aistudio.google.com/apikey` in Chrome, one-tap **"Paste karo"** from clipboard, live **"Test Connection"** verification against the Gemini `models` endpoint, and encrypted storage via `SecureApiKeyStore`. |
| **2. Phone** | Let Rafel Use Your Phone | Batch **"Allow available permissions"** button + 10 individual permission cards (Microphone, Notifications, Camera, Contacts, SMS, Calls, Location, Gallery, Bluetooth, Calendar) with live `Allowed / Pending` status badges and `ON_RESUME` auto-refresh. |
| **3. Active** | Keep Rafel Active | 5 Android system enhancement cards linking directly to system settings: Battery Optimization, Display Over Other Apps, Notification Access, Accessibility Service, and Default Digital Assistant. |

---

## System Architecture

```text
┌─────────────────────────────────────────────────────────────────────────┐
│                         UI & Entry Points (Compose)                     │
│  MainActivity · SetupFlowScreen · HomeScreen · ChatScreen · Settings    │
│  WhiteboardScreen · BrowserActivity · AppLockScreen · FloatingOverlay   │
└───────────────┬───────────────────────────────┬─────────────────────────┘
                │                               │
                ▼                               ▼
┌───────────────────────────────┐ ┌───────────────────────────────────────┐
│   LiveSessionManager (WS)     │ │    RafelConversationManager (REST)    │
│ • Gemini Live Bidi WebSocket  │ │ • Chat + VoiceFallbackOrchestrator    │
│ • Audio Input (16kHz PCM)     │ │ • AssistantIntentRouter (Hi/En/Hing)  │
│ • Audio Output (24kHz PCM)    │ │ • Fast-path local tool execution      │
│ • Model Failover & Fallback   │ │ • Streaming & GeminiTextClient        │
└───────────────┬───────────────┘ └───────────────┬───────────────────────┘
                │                               │
                └──────────────┬────────────────┘
                               ▼
┌─────────────────────────────────────────────────────────────────────────┐
│                     Unified Tool Execution Pipeline                     │
│  1. ToolRegistry (73 canonical tools, aliases, parameter validation)    │
│  2. RafelToolDeclarations (single Live & REST JSON schema source)       │
│  3. ToolSafetyGate (turn verification, transcript/intent guardrails)    │
│  4. ToolPermissionCoordinator (runtime & Settings prompt + resume flow) │
│  5. ToolExecutionEngine (IO dispatch, hardware verification)            │
│  6. ToolSelfRecovery & ToolExecutionTracker (honest errors & telemetry) │
└───────┬──────────────────────────┬──────────────────────────┬───────────┘
        │                          │                          │
        ▼                          ▼                          ▼
┌──────────────────┐    ┌─────────────────────┐    ┌──────────────────────┐
│ Device & UI Ctrl │    │  Local Persistence  │    │  External / Sensors  │
│ PhoneControlMgr  │    │ RafelMemoryDatabase │    │ CameraVisionManager  │
│ RafelAccessibility    │  (Room v5, 9 tables)│    │ ScreenCaptureManager │
│ AppLauncherTool  │    │ SecureApiKeyStore   │    │ ComposioManager      │
│ SosManager       │    │ BackupManager (JSON)│    │ IncomingCallManager  │
└──────────────────┘    └─────────────────────┘    └──────────────────────┘
```

---

## 73 Canonical Tools & Hands-Free Capabilities

Every tool is defined in `ToolRegistry.kt` and exposed through identical schemas in `RafelToolDeclarations.kt`:

| Category | Tools |
| :--- | :--- |
| **App & Web Navigation** | `openApp`, `deepLinkAction` (Amazon, Flipkart, Spotify, Maps), `openInBrowser`, `openSettings`, `openCamera`, `openGallery` (`showPhotos`) |
| **Calling & Telephony** | `searchContacts`, `searchAndCallContact`, `getRecentCalls`, `getSimCardInfo`, `announceIncomingCall`, `handleIncomingCallAction` |
| **Messaging & Email** | `sendWhatsAppMessage`, `composeMessage`, `sendSms`, `sendGmail`, `readRecentMessages`, `explainMessage`, `clearMessageCache`, `configureAutoReply`, `summarizeGroupMessages` |
| **Accessibility & Tap-by-Number** | `performAccessibilityAction` (`show_numbers`, `hide_numbers`, `tap_number`, `type_text`, `click`, `back`, `home`, `recents`, `notifications`, `quick_settings`, `scroll_up/down/left/right`), `accessibilityGesture`, `clickTextOnScreen`, `readScreenText`, `openNotificationPanel`, `openQuickSettings` |
| **Device & Media Controls** | `toggleTorch`, `adjustVolume`, `setVolumePercent`, `setBrightness`, `toggleDeviceSetting` (`dnd`, `silent`, `bluetooth`, `wifi`, `hotspot`, `autorotate`), `getDeviceStatus`, `searchYouTube`, `playMedia`, `playMusicVibe`, `controlMedia` |
| **Vision & Screen Share** | `startCameraVision`, `stopCameraVision`, `captureCameraSnapshot`, `scanQrBarcode`, `flipCamera`, `describeScreen` (`analyzeScreenContent`), `stopScreenShare` |
| **Clock, Calendar & Location** | `setAlarm`, `setTimer`, `setReminder`, `scheduleDailyTask`, `addCalendarEvent`, `getCurrentLocation` (`whereAmI`), `openMaps` (`navigate`) |
| **Memory, Notes & Expenses** | `saveMemory`, `recallMemory`, `saveNote`, `getNotes`, `readClipboard`, `writeClipboard`, `logExpense`, `getExpenseSummary` |
| **Automation, Rules & Study** | `runRoutine`, `getDailyBriefing`, `setDrivingMode`, `runMacro`, `saveUserRule`, `listUserRules`, `deleteUserRule`, `showWhiteboard` |
| **Safety, Confirmation & Integrations** | `confirmPendingAction`, `cancelPendingAction`, `triggerSos` (Live Voice only), `connectAppViaComposio`, `listConnectedComposioApps`, `executeComposioAction` |

---

## 31 Tracked Capabilities (Self-Awareness Engine)

`CapabilityRegistry` dynamically inspects live Android permissions, API keys, network connectivity, hardware features (e.g., camera flash), installed apps, and user toggles across **31 capabilities**:

- **AI & Voice**: `ai_chat`, `gemini_live`, `voice_fallback`, `microphone`, `wake_word` (+ `offline_local_llm` honestly flagged as `NOT_IMPLEMENTED`)
- **Vision & Screen**: `camera_vision`, `qr_scanner`, `screen_capture`
- **Device Control**: `app_launcher`, `phone_controls`, `location_maps`, `floating_overlay`
- **Communication**: `phone_calls`, `whatsapp`, `sms_messaging`, `email_gmail`, `notifications`
- **Productivity & Automation**: `reminders`, `routines`, `macros`, `memory`, `notes`, `expenses`, `browser`, `whiteboard`, `local_backup`
- **Privacy, Security & Integrations**: `sos`, `security_lock`, `composio_apps` (+ `cloud_account_sync` planned for future release)

---

## Database Schema (Room)

RAFEL uses **Room (`rafel_memory.db`, schema version 5)** with explicit incremental migrations (`MIGRATION_1_2` through `MIGRATION_4_5`) across **9 entities**:

1. `conversation_turns` — Full text and voice chat history (`role`, `text`, `messageType`, `timestamp`)
2. `user_memories` — Persistent user facts and preferences (`key`, `value`, `category`, `updatedAt`)
3. `notes` — Saved personal notes (`content`, `createdAt`)
4. `reminders` — Timed local notification reminders (`title`, `triggerAtMillis`, `isCompleted`, `createdAt`)
5. `expenses` — Categorized spending logs (`amount`, `category`, `note`, `timestamp`)
6. `user_rules` — Custom user behavioral instructions injected into AI context (`ruleText`, `category`, `isActive`)
7. `activity_history` — Tool execution audit log (`toolName`, `summary`, `status`, `timestamp`)
8. `scheduled_tasks` — Daily recurring tasks and briefings (`title`, `actionType`, `actionPayload`, `hour`, `minute`)
9. `auto_reply_logs` — History of automated replies (`platform`, `senderName`, `replyMode`, `repliedAt`)

Full database contents can be exported and restored locally in JSON format via `BackupManager`.

---

## Security, Safety & Privacy

- **Encrypted API Key Storage**: Gemini API keys are stored using `EncryptedSharedPreferences` (`androidx.security:security-crypto`) via `SecureApiKeyStore` and validated safely without ever hardcoding keys in source code.
- **Safety Gate & Confirmation Banner**: Sensitive actions (`searchAndCallContact`, `sendSms`, `sendWhatsAppMessage`) require explicit confirmation (`PendingAction` UI/voice confirm) by default. Users can optionally enable per-action "Always Allow" via `ToolTrustPreferences`, while **Emergency SOS (`triggerSos`) is never bypassable**.
- **Password & Privacy Guards**: `RafelAccessibilityService` explicitly skips `isPassword` fields when reading screen text or indexing clickable nodes.
- **App Lock & Touch Guard**: Optional PIN and Biometric unlock (`androidx.biometric`) plus accidental-touch protection (`SecurityManager`, `AppLockScreen`).
- **Honest Verification & Self-Recovery**: Hardware and UI actions report true verification results (flash torch callbacks, `AudioManager` stream levels, `Settings.System` brightness, `WRITE_SETTINGS` checks, WhatsApp draft vs. verified send state) rather than faking success.

---

## Permissions Overview

RAFEL requests permissions **on demand** via `ToolPermissionCoordinator` (and optionally in Onboarding Step 2/3), resuming the interrupted tool automatically once granted:

- **Runtime Permissions**: `RECORD_AUDIO`, `POST_NOTIFICATIONS`, `CAMERA`, `READ_CONTACTS`, `CALL_PHONE`, `SEND_SMS`, `READ_SMS`, `ACCESS_FINE_LOCATION` / `ACCESS_COARSE_LOCATION`, `BLUETOOTH_CONNECT`, `READ_CALENDAR` / `WRITE_CALENDAR`, `READ_PHONE_STATE`, `READ_CALL_LOG`, `ANSWER_PHONE_CALLS`.
- **Special System Access**:
  - `Rafel Automation Service` (`BIND_ACCESSIBILITY_SERVICE`) — Tap-by-Number badges, UI gestures, screen text reading, WhatsApp chat navigation.
  - `Display Over Other Apps` (`SYSTEM_ALERT_WINDOW`) — Floating assistant orb & edge lighting.
  - `Notification Access` (`BIND_NOTIFICATION_LISTENER_SERVICE`) — Message reader, summaries & auto-reply.
  - `Modify System Settings` (`WRITE_SETTINGS`) — Screen brightness & auto-rotate.
  - `Do Not Disturb Access` (`ACCESS_NOTIFICATION_POLICY`) — DND / silent toggles.
  - `Ignore Battery Optimizations` (`REQUEST_IGNORE_BATTERY_OPTIMIZATIONS`) — Background voice reliability.

---

## Project Structure

```text
.
├── .env.example                          # Optional COMPOSIO_API_KEY placeholder
├── .github/workflows/build-apk.yml       # CI workflow for building & releasing debug APK
├── app/
│   ├── build.gradle.kts                  # App Gradle config (minSdk 24, targetSdk 36, Compose, KSP, Room)
│   ├── schemas/                          # Exported Room database schemas (v1–v5)
│   └── src/
│       ├── main/
│       │   ├── AndroidManifest.xml
│       │   ├── res/                      # Strings, accessibility & voice interaction XML, adaptive icons
│       │   └── java/com/example/
│       │       ├── MainActivity.kt
│       │       ├── RafelForegroundService.kt
│       │       ├── accessibility/        # RafelAccessibilityService, Tap-by-Number indexing & canvas overlay
│       │       ├── ai/                   # GeminiTextClient, AIModelManager, SecureApiKeyStore, Persona
│       │       ├── avatar/               # Avatar reactivity controller
│       │       ├── camera/               # CameraX Vision + ML Kit QR/Barcode scanner
│       │       ├── capability/           # 31-capability CapabilityRegistry & SelfAwarenessEngine
│       │       ├── composio/             # Composio API client, app catalog & action manager
│       │       ├── conversation/         # Unified Chat & Voice REST controller
│       │       ├── floating/             # FloatingOverlayManager, EdgeLighting, FloatingService
│       │       ├── live/                 # Gemini Live Bidi WebSocket session manager
│       │       ├── memory/               # Room DB, DAOs, MemoryManager, UserRuleManager, BackupManager
│       │       ├── messaging/            # Multi-platform adapters, AutoReplyManager, Digest engine
│       │       ├── notification/         # NotificationListenerService
│       │       ├── phone/                # PhoneControlManager, IncomingCallManager, CallService
│       │       ├── screen/               # MediaProjection screen share service
│       │       ├── security/             # SecurityManager & SosManager
│       │       ├── tools/                # ToolRegistry, Declarations, SafetyGate, Coordinator, Engine
│       │       ├── ui/                   # SetupFlowScreen, HomeScreen, ChatScreen, Settings, Whiteboard, Browser
│       │       ├── util/                 # PermissionHelper
│       │       └── voice/                # MicrophoneManager, VAD, Playback, WakeWord, Fallback, AssistActivity
│       └── test/java/com/example/        # 37+ Robolectric & JVM unit test suites
├── gradle/libs.versions.toml             # Centralized version catalog
└── settings.gradle.kts
```

---

## Setup & Build Instructions

### Prerequisites

- **JDK 21** (Temurin recommended)
- **Android SDK** (`platforms;android-36.1`, `build-tools;36.0.0`)
- **Gradle 9.3.1** (or included `./gradlew` wrapper)

### 1. Clone & Configure Optional Secrets

```bash
git clone https://github.com/OWNER/REPO.git
cd REPO
```

*(Optional)* For **Composio Connected Apps**, create a `.env` file (gitignored) from `.env.example`:

```dotenv
COMPOSIO_API_KEY=your_composio_api_key_here
```

> **Note:** Your **Gemini API Key** does **not** need to be hardcoded at build time. Users enter and verify it securely inside the app during **Onboarding Step 1** (or **Settings → Assistant**), where it is stored encrypted on-device.

### 2. Prepare Debug Keystore & Build APK

The debug build configuration uses `debug.keystore` at the repository root (auto-restorable from `debug.keystore.base64` on CI/Linux):

```bash
tr -d '[:space:]' < debug.keystore.base64 | base64 -d > debug.keystore
gradle :app:assembleDebug
```

Generated APK path:
```text
app/build/outputs/apk/debug/app-debug.apk
```

---

## Testing

RAFEL includes **37 Robolectric + JUnit test suites** (`260+` tests) covering tool registry parity, safety gates, argument validation, permission recovery, Gemini Live WebSocket handshake & fallback, Tap-by-Number accessibility indexing, WhatsApp/YouTube reliability, memory persistence, and UI behavior — without requiring an emulator.

Run all unit & Robolectric tests locally:

```bash
gradle :app:testDebugUnitTest
```

Run Android Lint:

```bash
gradle :app:lintDebug
```

---

## GitHub Actions CI/CD

The included workflow (`.github/workflows/build-apk.yml`) automatically runs on every push/PR to `main` or `master` (and manually via `workflow_dispatch`):

1. Sets up JDK 21, Android SDK (`android-36.1`), Build Tools (`36.0.0`), and Gradle `9.3.1`.
2. Restores the consistent debug signing key (`DEBUG_KEYSTORE_BASE64` secret → `debug.keystore.base64` fallback).
3. Runs `gradle :app:assembleDebug`.
4. Verifies signature, badging, and zipalign (`apksigner`, `aapt2`, `zipalign`).
5. Uploads `RAFEL-debug.apk` as a workflow artifact and publishes it to the **`latest-debug`** GitHub Release.
