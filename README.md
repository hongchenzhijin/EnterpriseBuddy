# Enterprise Buddy

An AI operations partner for a student or small business in Malaysia. The owner chats with an agent that knows the shop's sales, stock, suppliers, orders and customers. It plans the next steps, and only the steps the owner approves are carried out.

Everything is synthetic or simulated: nothing is really paid, posted, ordered or sent.

| Part | Built with |
|---|---|
| Backend | Java 21: the JDK's own HTTP server, plus SQLite for the demo Shopee shop |
| AI | ILMU API (`ilmu-glm-5.3` for the chat, `ilmu-glm-5.3-flash` for short background jobs) |
| Post photos | Muse Image (`muse-image-1.0`); a plain poster is used if it fails |
| Frontend | Plain HTML, CSS and JavaScript in `web/` |
| Hosting | Firebase Hosting in front of Cloud Run, no Docker |

## Run it locally

You need JDK 21 and Maven.

1. Copy `.env.example` to `.env` and set `ILMU_API_KEY` (from https://console.ilmu.ai/dashboard/keys) and `MUSE_API_KEY` (from https://dev.meta.ai).
2. Double-click `run.bat`, or run:

```
mvn package
java -jar target/enterprise-buddy.jar
```

3. Open http://127.0.0.1:8090.

Without a key everything works except the AI features. `java -jar target/enterprise-buddy.jar cli po list` runs one toolkit command.

Demo apps: `/whatsapp/`, `/instagram/`, `/linkedin/`, `/shop/` and `/shopee/`.

## Publish it on Firebase

You need a Firebase project on the **Blaze** plan, the [gcloud CLI](https://cloud.google.com/sdk/docs/install) and the Firebase CLI. Sign in once with `gcloud auth login` and `firebase login`, then:

```
powershell -ExecutionPolicy Bypass -File deploy.ps1 -Project your-project-id
```

The script asks for the ILMU key, the Muse key and a website password the first time and keeps them in Secret Manager. Run it again to publish changes.

- **Always on or not.** By default the app sleeps when nobody uses it, so auto-replies, scheduled posts and the daily list run only while somebody has a page open. Add `-AlwaysOn` to keep one instance running; that is billed around the clock.
- **Data** is kept in a private Cloud Storage bucket. Only one instance runs at a time. A new deployment can lose the last few seconds of changes, so do not deploy during a demo.
- **Changing a secret:** `gcloud secrets versions add ilmu-api-key --data-file=-`, then deploy again.

## How it works

```
Browser ── Firebase Hosting ── Cloud Run (Java)
                                 ├─ server/   pages, /api routes, live updates, saving to the bucket
                                 ├─ agent/    ILMU and Muse clients, agent loop, plans and approvals, small AI jobs
                                 ├─ toolkit/  every calculation: sales, stock, supplier scores, purchase orders
                                 ├─ console/  the owner's app data: orders, customers, money, posts, roadmap
                                 └─ shopee/   the simulated Shopee shop and its agent
```

1. The agent gets `agent_rules.md`, a live snapshot of the business and the owner's message.
2. It can only read: read-only toolkit commands, files under `data/` and `demo/`, and public web pages.
3. It returns a plan. Java fills in the costs and checks every MYR figure in the reply against the data.
4. After approval Java runs the approved steps from a fixed list and verifies the result.

`docs/DEMO_CHANNELS_API.md` explains how another demo app can send messages in.

## Tests

`mvn test` checks the calculations against independently recorded results, the agent loop against a local stand-in for the ILMU API, the safety rules, and that data survives a restart.
