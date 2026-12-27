# MeetMind AI: Intelligent Real-Time Collaboration & Meeting Platform

[![Java](https://img.shields.io/badge/Java-21-orange.svg?logo=openjdk)](https://openjdk.org/)
[![Spring Boot](https://img.shields.io/badge/Spring%20Boot-3.4.1-brightgreen.svg?logo=springboot)](https://spring.io/projects/spring-boot)
[![Kotlin](https://img.shields.io/badge/Kotlin-2.0+-purple.svg?logo=kotlin)](https://kotlinlang.org/)
[![Jetpack Compose](https://img.shields.io/badge/Jetpack%20Compose-Android-4285F4.svg?logo=android)](https://developer.android.com/jetpack/compose)
[![LiveKit](https://img.shields.io/badge/LiveKit-SFU%20WebRTC-007ACC.svg)](https://livekit.io/)
[![Google Gemini](https://img.shields.io/badge/Google%20Gemini-3.5%20Flash-4285F4.svg?logo=google)](https://ai.google.dev/)
[![PostgreSQL](https://img.shields.io/badge/PostgreSQL-15%2F18-blue.svg?logo=postgresql)](https://www.postgresql.org/)
[![Redis](https://img.shields.io/badge/Redis-7-red.svg?logo=redis)](https://redis.io/)
[![Kafka](https://img.shields.io/badge/Kafka-7.4-black.svg?logo=apachekafka)](https://kafka.apache.org/)
[![License](https://img.shields.io/badge/License-MIT-green.svg)](LICENSE)

MeetMind AI is a next-generation video conferencing and collaborative intelligence platform engineered to eliminate language barriers, automate meeting administration, and enable autonomous participation. Powered by **Google Gemini 3.5 Flash**, **Spring Boot 3.4.1**, **LiveKit WebRTC SFU**, and **Jetpack Compose Android**, MeetMind AI transforms remote collaboration from simple streaming into an active, context-aware intelligence layer.

---

## Table of Contents

- [Core Value Proposition](#core-value-proposition)
- [Key Features](#key-features)
- [System Architecture](#system-architecture)
- [Technology Stack](#technology-stack)
- [Database Schema & ER Model](#database-schema--er-model)
- [Repository Structure](#repository-structure)
- [Getting Started](#getting-started)
  - [Prerequisites](#prerequisites)
  - [Environment Configuration](#environment-configuration)
  - [Option A: Docker Compose (Full Stack)](#option-a-docker-compose-full-stack)
  - [Option B: Local Backend (Maven / Dev Mode)](#option-b-local-backend-maven--dev-mode)
  - [Option C: Web Client (React + Vite)](#option-c-web-client-react--vite)
  - [Option D: Android Client Build & Installation](#option-d-android-client-build--installation)
- [Verification & Real-Time Testing](#verification--real-time-testing)
- [API Reference](#api-reference)
- [WebRTC Media & Network Topologies](#webrtc-media--network-topologies)
- [Security & Production Hardening](#security--production-hardening)
- [License](#license)

---

## Core Value Proposition

Modern hybrid organizations face three primary bottlenecks during video conferences:
1. **Linguistic Fragmentation**: Multilingual cross-border teams miss key nuances due to language barriers.
2. **Double-Booking & Executive Absence**: Key stakeholders miss crucial decisions because they cannot attend every meeting.
3. **Information Loss**: Meeting action items, contextual decisions, and technical commitments are rarely captured accurately or followed up on.

**MeetMind AI directly solves these issues:**
- **Zero-Latency Multilingual Translation**: Automatically translates live speech between English, Hindi, and Marathi in real time, delivering localized subtitles to every participant.
- **Autonomous AI Representative (Proxy)**: Acts as an intelligent delegate for busy or absent hosts, speaking and responding based on pre-configured knowledge bases, constraints, and authority levels.
- **In-Meeting Context Copilot**: Answers spoken questions instantly using the live transcript stream ("What did Sarah commit to regarding the cloud migration?").
- **Automated Meeting Intelligence**: Auto-generates structured executive summaries, segmented action items with assigned owners, and sentiment trajectories once a call concludes.

---

## Key Features

### 1. Real-Time Multilingual Translation Engine
- Supports bi-directional and multi-hop translations: **English $\leftrightarrow$ Marathi $\leftrightarrow$ Hindi**.
- Hybrid translation pipeline leveraging **Google Gemini 3.5 Flash** with deterministic algorithmic fallbacks to ensure zero dropped subtitles.
- Real-time STOMP WebSocket broadcast over `/topic/meeting/{meetingId}/translations`.
- Full UTF-8 Unicode compliance across all HTTP/REST and WebSocket payloads.

### 2. Autonomous AI Representative (Proxy Participant)
- Configure an autonomous agent for any host or team member via [AiRepresentativeController.java](file:///d:/MeetMind_AI/meetmind-backend/src/main/java/com/meetmind/controller/AiRepresentativeController.java).
- Defines a persona, allowed knowledge domain, tone, and decision authority (e.g., *“Authorized to approve budgets up to $75,000 USD”*).
- Participates in meetings on the user's behalf: processes queries addressed to the absent user, generates contextual spoken responses, and logs decisions with full auditability.

### 3. In-Meeting Context-Aware Copilot ("Ask Meeting AI")
- Real-time Q&A assistant accessible to meeting attendees.
- Context is assembled dynamically from the live transcript sliding window.
- Powered by low-temperature Gemini 3.5 Flash prompts strictly grounded in the meeting's verified transcript to eliminate hallucinations.

### 4. Post-Meeting Intelligence & Automated Analytics
- Automatically triggered upon meeting conclusion (`POST /api/meetings/{id}/end`).
- Extracts:
  - **Executive Summary**: Overview of topics, agreements, and challenges.
  - **Action Items**: Concrete tasks with assignees and estimated deadlines.
  - **Key Discussion Points**: Grouped by topic and timeline.
- Email delivery to all participants via Spring Mail.

### 5. High-Performance WebRTC & Media Engine
- **Primary Media Path**: [LiveKit SFU](https://livekit.io/) providing sub-100ms multi-party video and audio streaming, adaptive bitrate switching, and simulcast.
- **NAT Traversal & Relay Fallback**: Integrated **Coturn** STUN/TURN server providing UDP/TCP relay for restricted corporate firewalls and symmetric NATs.
- **Dual-Stream Screen Sharing**: High-framerate desktop and application sharing alongside camera video.

---

## System Architecture

```mermaid
graph TD
    subgraph Clients["Presentation Layer"]
        AndroidApp["Android App (Kotlin, Jetpack Compose, LiveKit SDK)"]
        WebClient["Web Client (React 19, Vite, Tailwind CSS)"]
    end

    subgraph Gateway["Edge & Ingress Layer"]
        Nginx["Reverse Proxy / TLS Terminator"]
        Coturn["Coturn STUN / TURN Relay (:3478, UDP 49160-49200)"]
        LiveKitSFU["LiveKit SFU Server (:7880, :7881, UDP :7882)"]
    end

    subgraph Backend["Application Layer (Spring Boot 3.4.1)"]
        REST["REST API Controllers (Auth, Meetings, AI, Recordings)"]
        STOMP["WebSocket / STOMP Message Broker (Chat, Transcripts, Signals)"]
        Security["Spring Security (JWT, Stateless, Role-Based Access)"]
        ServiceLayer["Core Services (MeetingIntelligence, HybridTranslation, AiProxy)"]
    end

    subgraph DataLayer["Persistence & Messaging"]
        Postgres[("PostgreSQL 15/18 (Flyway Migrations)")]
        RedisCache[("Redis 7 (Session Cache & Ephemeral State)")]
        KafkaBroker["Apache Kafka + Zookeeper (Distributed Event Bus)"]
        S3Storage[("Local Disk / MinIO / S3 Object Storage")]
    end

    subgraph AI["AI & Intelligence Layer"]
        GeminiFlash["Google Gemini 3.5 Flash API"]
        LocalNLP["Deterministic Local Fallback Engine"]
    end

    AndroidApp -->|REST / HTTPS| REST
    AndroidApp -->|STOMP / WSS| STOMP
    AndroidApp -->|WebRTC RTP / SRTP| LiveKitSFU
    AndroidApp -.->|ICE / TURN Relay| Coturn

    WebClient -->|REST / HTTPS| REST
    WebClient -->|STOMP / WSS| STOMP
    WebClient -->|WebRTC RTP / SRTP| LiveKitSFU

    REST --> Security
    Security --> ServiceLayer
    STOMP --> ServiceLayer

    ServiceLayer --> Postgres
    ServiceLayer --> RedisCache
    ServiceLayer --> KafkaBroker
    ServiceLayer --> S3Storage

    ServiceLayer -->|Gemini REST API| GeminiFlash
    ServiceLayer -.->|Fallback| LocalNLP
```

---

## Technology Stack

| Layer | Technologies & Frameworks | Description |
| :--- | :--- | :--- |
| **Backend Framework** | Java 21, Spring Boot 3.4.1 | High-throughput, stateless enterprise REST & WebSocket microservice |
| **Persistence** | PostgreSQL 15/18, Spring Data JPA, Hibernate, Flyway | Relational persistence with version-controlled schema migrations |
| **Caching & Messaging** | Redis 7, Apache Kafka 7.4, Zookeeper | Real-time session state, STOMP clustering, and multi-node event fanout |
| **Audio/Video Media** | LiveKit SFU (WebRTC), Coturn (STUN/TURN) | Ultra-low latency RTP/SRTP multi-party streaming and NAT traversal |
| **AI & LLM Services** | Google Gemini 3.5 Flash, Hybrid Translation Engine | Sub-second real-time translation, proxy participant persona, Q&A Copilot |
| **Android Client** | Kotlin 2.0+, Jetpack Compose, Material 3, Coroutines | Native Android app, reactive UI, LiveKit Android SDK, Retrofit, OkHttp |
| **Web Client** | React 19, TypeScript, Vite, Tailwind CSS 4, Axios | Responsive web dashboard and meeting participant portal |
| **DevOps & Containers** | Docker, Docker Compose, Adobe S3Mock, Maven Wrapper | Declarative containerized deployment for local and cloud environments |

---

## Database Schema & ER Model

MeetMind AI uses a fully normalized relational schema managed via Flyway migrations (`V1__baseline.sql`, `V2__ai_features.sql`).

```mermaid
erDiagram
    USERS ||--o{ MEETINGS : hosts
    USERS ||--o{ MEETING_PARTICIPANTS : joins
    USERS ||--o{ AI_REPRESENTATIVES : owns
    MEETINGS ||--o{ MEETING_PARTICIPANTS : includes
    MEETINGS ||--o| MEETING_SUMMARIES : produces
    MEETINGS ||--o{ MEETING_ACTION_ITEMS : generates
    MEETINGS ||--o{ TRANSCRIPTS : records
    MEETINGS ||--o{ CHAT_MESSAGES : logs
    AI_REPRESENTATIVES ||--o{ REPRESENTATIVE_LOGS : records

    USERS {
        uuid id PK
        string email UK
        string password_hash
        string display_name
        string role
        timestamp created_at
    }

    MEETINGS {
        uuid id PK
        string meeting_code UK
        string title
        string status
        uuid host_id FK
        timestamp scheduled_start
        timestamp actual_start
        timestamp actual_end
        boolean ai_proxy_enabled
    }

    MEETING_PARTICIPANTS {
        uuid id PK
        uuid meeting_id FK
        uuid user_id FK
        string role
        string preferred_language
        timestamp joined_at
        timestamp left_at
    }

    MEETING_SUMMARIES {
        uuid id PK
        uuid meeting_id FK
        text executive_summary
        jsonb key_topics
        string sentiment
        timestamp generated_at
    }

    MEETING_ACTION_ITEMS {
        uuid id PK
        uuid meeting_id FK
        string task_description
        string assignee_name
        timestamp due_date
        string status
    }

    TRANSCRIPTS {
        uuid id PK
        uuid meeting_id FK
        uuid speaker_id FK
        text original_text
        string original_language
        timestamp timestamp
    }

    AI_REPRESENTATIVES {
        uuid id PK
        uuid owner_id FK
        string persona_name
        text persona_instructions
        text knowledge_base
        string tone
        decimal approval_limit
        boolean is_active
    }

    REPRESENTATIVE_LOGS {
        uuid id PK
        uuid representative_id FK
        uuid meeting_id FK
        text query_received
        text response_generated
        timestamp created_at
    }
```

---

## Repository Structure

```
d:\MeetMind_AI\
├── meetmind-backend/                       # Spring Boot 3.4.1 Application
│   ├── src/main/java/com/meetmind/
│   │   ├── config/                        # Security, WebSocket, CORS, LiveKit configs
│   │   ├── controller/                    # REST API Controllers (Auth, Meetings, AI, LiveKit)
│   │   ├── entity/                        # JPA Entities (User, Meeting, Summary, ActionItem)
│   │   ├── repository/                    # Spring Data JPA Repositories
│   │   ├── service/                       # Business Logic (GeminiService, HybridTranslationProvider)
│   │   └── websocket/                     # STOMP Signaling & Translation Broadcast Handlers
│   ├── src/main/resources/
│   │   ├── db/migration/                  # Flyway Migration SQL scripts
│   │   └── application.yml                # Configuration profiles (dev, prod, test)
│   └── pom.xml                            # Maven dependencies & build definitions
│
├── android/                               # Native Android Jetpack Compose Application
│   ├── app/src/main/java/com/meetmind/
│   │   ├── ui/screens/                    # MeetingRoomScreen, HomeScreen, AuthScreen
│   │   ├── viewmodel/                     # MeetingViewModel, LiveKitRoomViewModel
│   │   ├── webrtc/                        # LiveKit WebRTC client & media tracks
│   │   └── network/                       # Retrofit API clients & FallbackNetworkInterceptor
│   ├── build.gradle.kts                   # Android Gradle build script
│   └── local.properties                   # Machine IP & SDK path definitions
│
├── web/                                   # React 19 + Vite Web Application
│   ├── src/                               # Components, pages, and API clients
│   └── package.json                       # Web dependencies & scripts
│
├── scripts/                               # Deployment, build, and management automation
│   ├── deploy_to_device.ps1               # Automated Android APK installer
│   └── run-stack.ps1                      # Complete Docker environment launcher
│
├── scratch/                               # Automated verification & test suites
│   └── test_all_features_realtime.ps1     # 6-phase live backend end-to-end integration test
│
├── docker-compose.yml                     # Full multi-container orchestrator
└── README.md                              # Main documentation (this file)
```

---

## Getting Started

### Prerequisites

- **Java Development Kit**: OpenJDK 21 LTS (`java -version`)
- **Container Runtime**: Docker Desktop 4.25+ with Docker Compose v2
- **Android Development**: Android Studio Ladybug / Koala, Android SDK 34, Android Platform Tools (`adb`)
- **Node.js**: Node.js 18+ and npm 9+ (for web client)
- **PowerShell**: PowerShell 7+ on Windows

---

### Environment Configuration

Create a `.env` file in the project root by copying `.env.example`:

```bash
cp .env.example .env
```

Configure your environment variables in `.env`:

```env
# Network Configuration (Set to your machine's LAN IP for phone access)
MEETMIND_PUBLIC_HOST=10.70.42.82

# Google Gemini AI Configuration
GEMINI_API_KEY=your_gemini_api_key_here
GEMINI_MODEL=gemini-3.5-flash
INTELLIGENCE_PROVIDER=hybrid
TRANSCRIPTION_PROVIDER=gemini

# Security & Secrets
JWT_SECRET=MDEyMzQ1Njc4OWFiY2RlZjAxMjM0NTY3ODlhYmNkZWY=
JWT_EXPIRATION=86400000

# LiveKit & Media Secrets
LIVEKIT_API_KEY=devkey
LIVEKIT_API_SECRET=secret
WEBRTC_TURN_USERNAME=meetmind
WEBRTC_TURN_CREDENTIAL=meetmind
```

---

### Option A: Docker Compose (Full Stack)

To launch the complete infrastructure (PostgreSQL, Redis, Kafka, Zookeeper, LiveKit, Coturn, and Backend) in Docker:

```powershell
# Set your host IP and start all containers
$env:MEETMIND_PUBLIC_HOST = "10.70.42.82"
docker compose up -d --build
```

Verify service health:
```powershell
docker compose ps
```

All services will be available:
- **REST & WebSocket API**: `http://10.70.42.82:8080`
- **LiveKit WebRTC SFU**: `ws://10.70.42.82:7880`
- **Coturn STUN/TURN**: `turn:10.70.42.82:3478`
- **PostgreSQL**: `localhost:5433` (Database: `meetmind`)
- **Redis**: `localhost:6379`

---

### Option B: Local Backend (Maven / Dev Mode)

For rapid development with in-memory H2 (PostgreSQL compatibility mode):

```powershell
cd d:\MeetMind_AI\meetmind-backend

# Set environment overrides
$env:GEMINI_API_KEY = "your_gemini_api_key_here"
$env:GEMINI_MODEL = "gemini-3.5-flash"
$env:INTELLIGENCE_PROVIDER = "hybrid"
$env:SPRING_DATASOURCE_URL = "jdbc:h2:mem:meetmind;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1"
$env:SPRING_DATASOURCE_USERNAME = "sa"
$env:SPRING_DATASOURCE_PASSWORD = ""
$env:SPRING_FLYWAY_ENABLED = "false"
$env:SPRING_KAFKA_ENABLED = "false"
$env:SPRING_JPA_HIBERNATE_DDL_AUTO = "update"
$env:PORT = "8080"
$env:MEETMIND_PUBLIC_HOST = "10.70.42.82"

# Run Spring Boot
.\mvnw.cmd spring-boot:run -DskipTests
```

Backend health check:
```powershell
Invoke-RestMethod -Uri "http://localhost:8080/actuator/health"
```

---

### Option C: Web Client (React + Vite)

```powershell
cd d:\MeetMind_AI\web
npm install
npm run dev
```

Open your browser at `http://localhost:5173`.

---

### Option D: Android Client Build & Installation

#### 1. Configure the Target Machine IP
Update `d:\MeetMind_AI\android\local.properties`:
```properties
sdk.dir=C:\\Users\\<username>\\AppData\\Local\\Android\\Sdk
meetmind.base.url=http://10.70.42.82:8080/
```

#### 2. Build the Debug APK
```powershell
cd d:\MeetMind_AI\android
.\gradlew.bat assembleDebug
```
The APK is output to:  
[app-debug.apk](file:///d:/MeetMind_AI/android/app/build/outputs/apk/debug/app-debug.apk)

#### 3. Install on Connected Device
Connect your Android phone via USB (with USB Debugging enabled):
```powershell
# Using the automated deployment script
powershell -ExecutionPolicy Bypass -File d:\MeetMind_AI\scripts\deploy_to_device.ps1
```
*Tip: If using USB tethering or a direct USB connection, run `adb reverse tcp:8080 tcp:8080` to allow the device to reach `localhost:8080` directly.*

---

## Verification & Real-Time Testing

MeetMind AI includes a comprehensive, automated end-to-end verification script located at [test_all_features_realtime.ps1](file:///d:/MeetMind_AI/scratch/test_all_features_realtime.ps1).

Run the automated validation suite:
```powershell
powershell -ExecutionPolicy Bypass -File d:\MeetMind_AI\scratch\test_all_features_realtime.ps1
```

### Verified Test Phases:
1. **User Authentication**: Automated registration and JWT token extraction for host and participants.
2. **Meeting Lifecycle**: Dynamic meeting creation (`mm-xxx-xxxx`), participant joining, and transition to `LIVE`.
3. **Real-Time Multilingual Translation**:
   - `EN -> MR` (*"Good morning team, welcome to our architecture sync."* $\rightarrow$ *"शुभ सकाळ टीम, आपल्या आर्किटेक्चर सिंकमध्ये तुमचे स्वागत आहे."*)
   - `MR -> EN` (*"डेटाबेस मायग्रेशन यशस्वीरित्या पूर्ण झाले आहे."* $\rightarrow$ *"Database migration completed successfully."*)
   - `EN -> HI` (*"Production deployment is confirmed for next Monday."* $\rightarrow$ *"अगले सोमवार के लिए प्रोडक्शन डिप्लॉयमेंट कन्फर्म हो गया है।"*)
4. **Autonomous AI Representative**:
   - Queries an absent host's proxy participant regarding approved budget.
   - Verified response: *"Speaking on behalf of Rahul Sharma (Host): Dr. Sharma has approved an infrastructure budget of 75,000 USD for the AWS migration."*
5. **In-Meeting Context Copilot ("Ask Meeting AI")**:
   - Queries Gemini 3.5 Flash on active discussion points grounded directly in the live transcript stream.
6. **Post-Meeting Intelligence Extraction**:
   - Concludes meeting (`ENDED`).
   - Generates executive summary and extracts concrete action items with assignees.

---

## API Reference

### Authentication (`/api/auth`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/api/auth/register` | Register new user account |
| `POST` | `/api/auth/login` | Authenticate and obtain JWT access token |
| `GET` | `/api/auth/me` | Fetch authenticated user profile |

### Meeting Lifecycle (`/api/meetings`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/api/meetings` | Create a new scheduled or instant meeting |
| `GET` | `/api/meetings/{id}` | Get meeting details by UUID or meeting code |
| `POST` | `/api/meetings/{id}/join` | Join meeting as an active participant |
| `POST` | `/api/meetings/{id}/end` | End meeting and trigger automated AI intelligence pipeline |

### WebRTC & Streaming (`/api/webrtc`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `GET` | `/api/webrtc/ice-servers` | Fetch dynamic STUN/TURN ICE server credentials |
| `POST` | `/api/webrtc/token` | Generate authenticated LiveKit room access token |

### Multilingual Translation (`/api/translate`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/api/translate/live` | Perform real-time sentence translation (`EN`, `MR`, `HI`) |

### AI Meeting Intelligence (`/api/meetings/{id}/intelligence`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/api/meetings/{id}/intelligence/assistant` | In-Meeting Copilot Q&A grounded on live transcript |
| `GET` | `/api/meetings/{id}/intelligence/summary` | Fetch post-meeting executive summary & action items |

### Autonomous AI Representative (`/api/ai-representative`)
| Method | Endpoint | Description |
| :--- | :--- | :--- |
| `POST` | `/api/ai-representative/config` | Create or update AI proxy persona, instructions, and limits |
| `POST` | `/api/ai-representative/respond` | Generate proxy spoken response during active conference |

---

## WebRTC Media & Network Topologies

MeetMind AI operates exclusively on the **LiveKit Full-Stack WebRTC architecture**:

1. **LiveKit SFU (Selective Forwarding Unit)**:
   - Primary high-scale topology powered by `livekit/livekit-server`.
   - Each client uploads 1 video and 1 audio stream to the SFU, regardless of meeting size.
   - The SFU intelligently forwards video layers (simulcast) to other participants based on active grid layout, viewport size, and network bandwidth.
   - Built-in TURN/ICE candidate negotiation eliminates symmetric NAT barriers.

2. **WebRTC Native Data Channels (`publishData`)**:
   - Zero-latency peer and room data distribution running directly over the WebRTC session:
     - **Lossy Mode (`DataPublishReliability.LOSSY`)**: Delivers real-time translated subtitles (`EN`, `MR`, `HI`) with sub-10ms delivery.
     - **Reliable Mode (`DataPublishReliability.RELIABLE`)**: Powers in-meeting text chat and AI representative notifications without requiring external STOMP socket overhead.

3. **Client-Side Rendering**:
   - Android Jetpack Compose integrates directly with `LiveKitVideoTrackView` (`io.livekit.android.compose.ui.VideoTrackView`) for hardware-accelerated video surface rendering, front-camera mirroring, and speakerphone/earpiece routing.

---

## Security & Production Hardening

- **Stateless JWT Authentication**: Every REST and WebSocket connection is cryptographically validated using HMAC-SHA256 tokens.
- **Short-Lived Media Tokens**: LiveKit tokens are granted per-meeting with strict participant TTLs (time-to-live).
- **Ephemeral TURN Credentials**: Prevents unauthorized relay bandwidth theft.
- **Prompt Injection Defense**: In-meeting AI prompts use strict role-delimited system instructions with sanitized transcript context.
- **Auditing & Metrics**: Integrated Spring Actuator endpoints (`/actuator/health`, `/actuator/metrics`, `/actuator/prometheus`) with token-gated management access.

---

## Contributing

1. Fork the repository.
2. Create a feature branch (`git checkout -b feature/amazing-feature`).
3. Commit your changes (`git commit -m 'Add amazing feature'`).
4. Push to the branch (`git push origin feature/amazing-feature`).
5. Open a Pull Request.

---

## License

This project is licensed under the MIT License — see the [LICENSE](LICENSE) file for details.
