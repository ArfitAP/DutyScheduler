# 🗓️ DutyScheduler

> A full-stack web application for fairly generating and managing monthly **on-duty (shift) schedules** for teams, departments, and organizations.

![Java](https://img.shields.io/badge/Java-25-007396?logo=openjdk&logoColor=white)
![Spring Boot](https://img.shields.io/badge/Spring%20Boot-4.0-6DB33F?logo=springboot&logoColor=white)
![Angular](https://img.shields.io/badge/Angular-21-DD0031?logo=angular&logoColor=white)
![PostgreSQL](https://img.shields.io/badge/PostgreSQL-DB-4169E1?logo=postgresql&logoColor=white)
![OR-Tools](https://img.shields.io/badge/OR--Tools-CP--SAT-FBBC04?logo=google&logoColor=black)
![Docker](https://img.shields.io/badge/Docker-Compose-2496ED?logo=docker&logoColor=white)

DutyScheduler lets teams organize themselves into **rooms**, collect each member's monthly availability and preferences, and then **automatically build a balanced duty roster** that spreads working hours fairly while respecting each person's wishes. Schedule generation is powered by a configurable optimization engine (a genetic algorithm by default, with an alternative Google OR-Tools CP-SAT solver).

---

## 📑 Table of Contents

- [Features](#-features)
- [Tech Stack](#-tech-stack)
- [Architecture](#-architecture)
- [Scheduling Engine](#-scheduling-engine)
- [Getting Started](#-getting-started)
- [Configuration](#-configuration)
- [Running with Docker](#-running-with-docker)
- [API Reference](#-api-reference)
- [Project Structure](#-project-structure)
- [Internationalization](#-internationalization)
- [License](#-license)

---

## ✨ Features

- **👥 Rooms & membership** — create a room, share its unique 10-character join code, invite users, and approve/decline join requests.
- **🔐 Authentication** — local sign-up/sign-in with JWT, plus **Google OAuth2** sign-in (with a username-setup step for new Google users). Passwords are BCrypt-hashed.
- **📝 Monthly applications** — members declare, per month, which days they **want**, which days they **don't want**, and whether they prefer their duties **grouped** into consecutive blocks.
- **⏰ Configurable day hours** — each day's duty length defaults to **8 h** on weekdays and **16 h** on weekends, and can be overridden per day per month.
- **🤖 Automatic schedule generation** — a background optimization job assigns exactly one person per day while balancing total hours and honoring preferences.
- **📅 Calendar view & public sharing** — browse a room's generated schedule by month; a public, read-only endpoint allows sharing without login.
- **🛠️ Admin tools** — manage users, assign roles, and reset passwords.
- **🌍 Multi-language UI** — English, German, and Croatian (frontend and backend messages).

---

## 🧰 Tech Stack

| Layer | Technologies |
|------|--------------|
| **Backend** | Java 25, Spring Boot 4.0 (Web, Data JPA, Security, Validation), Spring Security + JWT ([jjwt](https://github.com/jwtk/jjwt)), Google API Client (OAuth2), Google [OR-Tools](https://developers.google.com/optimization) CP-SAT, Hibernate |
| **Frontend** | Angular 21, RxJS, [@ngx-translate](https://github.com/ngx-translate/core) (i18n), TypeScript |
| **Database** | PostgreSQL |
| **Build** | Maven (wrapper included), Angular CLI / npm |
| **Deployment** | Docker, Docker Compose, Nginx (serves the production frontend) |

---

## 🏗️ Architecture

This is a monorepo with two independently deployable applications and a database:

```
DutyScheduler/
├── SchedulerAPI/      # Spring Boot REST API (backend)
├── WebScheduler/      # Angular single-page application (frontend)
├── docker-compose.yaml
└── README.md
```

```
┌──────────────────┐      REST / JSON (JWT)      ┌──────────────────┐      JPA      ┌──────────────┐
│   WebScheduler   │ ──────────────────────────► │   SchedulerAPI   │ ────────────► │  PostgreSQL  │
│  (Angular SPA)   │ ◄────────────────────────── │  (Spring Boot)   │ ◄──────────── │              │
└──────────────────┘                             └──────────────────┘               └──────────────┘
                                                          │
                                                          ▼
                                            Optimization engine (IScheduler)
                                       Genetic Algorithm  |  OR-Tools CP-SAT
```

### Core domain model

| Entity | Purpose |
|--------|---------|
| `User` | Account (local or Google), with roles `ROLE_USER` / `ROLE_ADMIN`. |
| `Room` | A team/organization. Has an owner, members, and a unique `roomCode`. |
| `RoomInvitation` / `RoomJoinRequest` | Invite users into a room, or request to join one. |
| `UserActive` | Marks a user as active (available for duty) in a given room + month. |
| `UserApplication` / `ApplicationDay` | A user's monthly preferences: wanted/not-wanted days and a `grouped` flag. |
| `RoomDayHours` | Per-day duty-hour overrides for a room/month. |
| `Schedule` / `UserDuty` | A generated monthly schedule and its per-day duty assignments (user + hours). |

---

## 🧠 Scheduling Engine

Schedule generation runs **asynchronously** on a background thread; a `DBStatus` busy flag lets the UI poll for completion (`.../isServerBusy/...`). All schedulers implement a common interface:

```java
public interface IScheduler extends Runnable {
    Schedule generateSchedule(LocalDate month, User generatedBy, Room room,
            List<UserActive> activeUsers, List<UserApplication> userApplications,
            Map<LocalDate, Integer> dayHoursMap);
}
```

Both implementations optimize the **same weighted soft-constraint objective**:

1. **Equal hours** — every active user should work close to the monthly average (`totalHours / numUsers`).
2. **Preferred days** — penalize assigning a user to a *not-wanted* day, and to any day not in their *wanted* set.
3. **Grouping / contiguity** — penalize splitting a user's duties into many non-consecutive blocks (for users who requested grouping).

### Implementations

- **`GeneticAlgorithmScheduler`** *(default)* — an integer-gene genetic algorithm (one gene per day = the assigned user) with elitism, tournament selection, uniform crossover, convergence-based **early stopping**, and **parallel restarts** across CPU cores. Per-run state is isolated so concurrent generations don't interfere.
- **`CpSatScheduler`** — a constraint-programming model solved with **Google OR-Tools CP-SAT** (`x[day][user]` booleans, exactly-one-per-day, the objective above). It returns the best solution found within a time budget.

> **Choosing an implementation:** the CP-SAT is wired in by default. To use genetic algorithm, swap the scheduler instantiation in `ScheduleService.generateSchedule(...)` — both classes share the same constructor signature. On this purely-soft, highly-symmetric objective the genetic algorithm reaches optimal-quality solutions faster; CP-SAT's strengths come out more when hard constraints are added.

---

## 🚀 Getting Started

### Prerequisites

- **Java 25** (JDK)
- **Node.js 20+** and npm
- **PostgreSQL** (local instance or container)
- **Maven** — not required globally; the project ships with the `./mvnw` wrapper

### 1. Clone

```bash
git clone https://github.com/ArfitAP/DutyScheduler.git
cd DutyScheduler
```

### 2. Database

Create a PostgreSQL database named `DutyScheduler` (the schema is created automatically via Hibernate `ddl-auto=update`, and roles are seeded on first run):

```sql
CREATE DATABASE "DutyScheduler";
```

The default connection (see [Configuration](#-configuration)) expects user `postgres` / password `0000` on `localhost:5432`. Adjust to match your environment.

### 3. Backend (SchedulerAPI)

```bash
cd SchedulerAPI
./mvnw spring-boot:run        # Windows: mvnw.cmd spring-boot:run
```

The API starts on **http://localhost:180**.

### 4. Frontend (WebScheduler)

```bash
cd WebScheduler
npm install
npm start                     # ng serve
```

The app is served at **http://localhost:4200** and talks to the API at `http://localhost:180/api/` (configured in `src/environments/environment.ts`).

> **Note on accounts:** new accounts are created with `ROLE_USER`. To grant `ROLE_ADMIN`, update the user's role directly in the database or via an existing admin account.

---

## ⚙️ Configuration

### Backend — `SchedulerAPI/src/main/resources/application.properties`

| Property | Default | Description |
|----------|---------|-------------|
| `server.port` | `180` | HTTP port for the API. |
| `spring.datasource.url` | `jdbc:postgresql://localhost:5432/DutyScheduler` | JDBC connection string. |
| `spring.datasource.username` / `password` | `postgres` / `0000` | Database credentials. |
| `spring.jpa.hibernate.ddl-auto` | `update` | Schema management strategy. |
| `dutyscheduler.app.jwtSecret` | *(demo value)* | HMAC secret for signing JWTs. **Change in production.** |
| `dutyscheduler.app.jwtExpirationMs` | `86400000` | Token lifetime (24 h). |
| `dutyscheduler.app.googleClientId` | *(demo value)* | Google OAuth2 client ID. |

These can be overridden with environment variables (e.g. `SPRING_DATASOURCE_URL`, `SPRING_DATASOURCE_USERNAME`, `SPRING_DATASOURCE_PASSWORD`), as the Docker Compose setup does.

### Frontend — `WebScheduler/src/environments/`

| Variable | `environment.ts` (dev) | `environment.prod.ts` (prod) |
|----------|------------------------|------------------------------|
| `apiBaseUrl` | `http://localhost:180/api/` | `https://schedulerapi-bm12.onrender.com/api/` |
| `googleClientId` | Google OAuth2 client ID | Google OAuth2 client ID |

> 🔒 The committed secrets (JWT secret, DB password, Google client ID) are demo values for local development. Replace them with your own and keep them out of source control for any real deployment.

---

## 🐳 Running with Docker

A `docker-compose.yaml` is provided to build and run all three services together:

```bash
docker compose up --build
```

| Service | Image / build context | Host port → container |
|---------|-----------------------|------------------------|
| `web` | `./WebScheduler` (Angular build → Nginx) | `4200` |
| `backend` | `./SchedulerAPI` (Maven build → JRE) | `1800 → 180` |
| `db` | `postgres` | `54320 → 5432` |

The backend container receives its datasource configuration via environment variables defined in the compose file.

---

## 📡 API Reference

All endpoints are served under the API root (e.g. `http://localhost:180`). Protected endpoints require an `Authorization: Bearer <JWT>` header. Authentication is **stateless** (no server sessions); `/api/auth/**`, `/api/public/**`, and `/api/test/**` are open, everything else requires a valid token.

### Authentication — `/api/auth`

| Method | Endpoint | Description |
|--------|----------|-------------|
| `POST` | `/signin` | Authenticate with username/password; returns a JWT. |
| `POST` | `/signup` | Register a new local account. |
| `POST` | `/google` | Sign in / register with a Google ID token. |
| `POST` | `/set-username/{userId}` | Complete profile by choosing a username (Google sign-up flow). |

### Rooms — `/api/rooms` *(authenticated)*

| Method | Endpoint | Description |
|--------|----------|-------------|
| `POST` | `/` | Create a room. |
| `PUT` | `/{roomId}` | Update a room. |
| `DELETE` | `/{roomId}` | Delete a room. |
| `GET` | `/my` | List rooms the current user owns or belongs to. |
| `GET` | `/{roomId}` | Get room details. |
| `POST` / `DELETE` | `/{roomId}/members/{userId}` | Add / remove a member. |
| `GET` / `POST` | `/{roomId}/day-hours/{mon}` | Get / set per-day duty hours for a month. |
| `POST` | `/{roomId}/invite/{userId}` | Invite a user to the room. |
| `GET` | `/invitations` | List the current user's pending invitations. |
| `POST` | `/invitations/{invitationId}/accept` · `/decline` | Respond to an invitation. |
| `POST` | `/join-request` | Request to join a room (by room code). |
| `GET` | `/my-join-requests` | The current user's join requests. |
| `GET` | `/{roomId}/join-requests` | Pending join requests for a room. |
| `POST` | `/join-requests/{requestId}/approve` · `/reject` | Resolve a join request. |
| `GET` | `/users` | List users (e.g. for inviting). |

### Scheduling — `/api/schedule` *(authenticated)*

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/rooms/{roomId}/userapplications/{userid}/{mon}` | Get a user's application for a month. |
| `POST` | `/rooms/{roomId}/adduserapplications` | Submit/save a user's monthly application. |
| `GET` | `/rooms/{roomId}/schedule/{mon}` | Get the generated schedule for a month. |
| `GET` | `/rooms/{roomId}/usersforactivation/{mon}` | List users available to activate for a month. |
| `POST` | `/rooms/{roomId}/saveUserActivesInMonth/{mon}/{userid}` | Set the active users for a month. |
| `GET` | `/rooms/{roomId}/generateSchedule/{mon}/{userid}` | Trigger schedule generation (runs in the background). |
| `GET` | `/rooms/{roomId}/isServerBusy/{mon}` | Poll whether generation is in progress. |
| `GET` | `/getUserRole/{username}` 🛡️ | Get a user's role. |
| `POST` | `/setUserRole` 🛡️ | Assign a user's role. |
| `GET` | `/admin/users` 🛡️ | List all users. |
| `POST` | `/admin/changePassword` 🛡️ | Reset a user's password. |

🛡️ = requires `ROLE_ADMIN`.

### Public — `/api/public/schedule` *(no auth)*

| Method | Endpoint | Description |
|--------|----------|-------------|
| `GET` | `/rooms/{roomId}/schedule/{mon}` | Read-only schedule view for sharing. |

---

## 📂 Project Structure

```
SchedulerAPI/
└── src/main/java/com/duty/scheduler/
    ├── controllers/     # REST endpoints (Auth, Room, Schedule, Public, Test)
    ├── services/        # Business logic (RoomService, ScheduleService, DBStatus, ...)
    ├── schedulers/      # Optimization engine
    │   ├── IScheduler.java
    │   ├── GeneticAlgorithmScheduler.java   # GA (default) + Individual, Population, GaContext
    │   └── CpSatScheduler.java              # OR-Tools CP-SAT alternative
    ├── models/          # JPA entities (User, Room, Schedule, UserDuty, ...)
    ├── repository/      # Spring Data JPA repositories
    ├── security/        # JWT filter, entry point, WebSecurityConfig, UserDetails
    ├── payload/         # Request/response DTOs for auth
    ├── DTO/             # Data-transfer objects for the API
    └── DataInitializer.java                 # Seeds roles, backfills room codes

WebScheduler/
└── src/app/
    ├── auth/            # login, register, profile, username-setup
    ├── scheduler/       # home, board-admin, room-create, room-manage,
    │                    # room-calendar, room-user-select
    ├── _services/       # auth, room, user, admin, theme, language, color
    ├── _models/         # TypeScript domain models
    ├── _helpers/        # HTTP auth interceptor, admin route guard
    └── app-routing.module.ts
```

### Frontend routes

| Route | Page |
|-------|------|
| `/home` | Landing / dashboard |
| `/login`, `/register`, `/set-username` | Authentication flows |
| `/profile` | User profile |
| `/admin` | Admin board *(admin guard)* |
| `/room/create` | Create a room |
| `/room/:id` | Manage a room |
| `/room/:id/calendar` | Monthly schedule calendar |
| `/room/:id/select` | Activate users / submit applications |

---

## 🌍 Internationalization

The UI and server messages are available in **English (en)**, **German (de)**, and **Croatian (hr)**. The frontend uses `@ngx-translate`; the backend provides locale-specific `messages_*.properties`.

---

## 📄 License

No license has been specified for this project. All rights reserved by the author unless a license is added.

---

<p align="center">Made with ☕ and 🧬 by <a href="https://github.com/ArfitAP">ArfitAP</a></p>
