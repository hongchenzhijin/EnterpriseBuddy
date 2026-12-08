# Enterprise Buddy

Enterprise Buddy is an AI operations partner for students and small businesses in Malaysia. The owner chats with an agent that knows the shop's sales, stock, suppliers, orders and customers, and that can plan the next steps and help carry them out.

**Live site: https://enterprise-buddy.web.app**

This `cloud` branch is the version behind the live site. To run Enterprise Buddy on your own computer, use the [`main` branch](https://github.com/hongchenzhijin/EnterpriseBuddy/tree/main), which has a download and user ID and password accounts. The two branches are separate versions and are never merged, so a change to one must be copied to the other.

To publish this branch: `.\deploy.ps1 -Project <your Firebase project>`.

## The problem

A student selling snacks on campus does every job alone: answering WhatsApp, counting stock, comparing suppliers, posting on Instagram and tracking cash. The information sits in separate apps and notebooks, so it is hard to see what to do next. A general chatbot can give advice, but it does not know the shop's numbers and cannot act on them.

## What it does

| The owner wants to | Enterprise Buddy |
|---|---|
| Know how the business is doing | Answers in chat with charts drawn from the shop's own records, and points out problems such as low stock |
| Restock | Works out what is needed, scores suppliers and drafts purchase orders for approval |
| Handle customers | Puts WhatsApp, Instagram, LinkedIn and shop chats in one inbox, and can take orders by auto-reply |
| Track money | Combines sales, orders, expenses and supplier payments in one Money Flow |
| Sell more | Writes and schedules social posts, and messages customers who have stopped buying |
| Run a Shopee shop | Checks orders, products, reviews, service and sales, then proposes fixes |
| Find a helper | Scores candidates against the role the owner needs |
| Stay on track | Turns goals and routines into a daily list and a task checklist |
| Get reminded | A pet (parrot, cat or dog) shows new users around, says what can be done now and opens a new chat when tapped. Set it up in Tools → Pet |

## Why the owner can trust it

- **The owner stays in control.** By default, plans wait for approval. Small changes the owner asks for in chat, such as recording a sale, happen at once and come with an Undo button. The owner can also choose to be asked every time, or to let plans run automatically.
- **Code does the maths.** Java calculates sales, stock, supplier scores and order totals. The AI explains them.
- **Auto-reply cannot give money away.** Customer messages recognised as asking about refunds, complaints, discounts, allergies or halal food go to the owner, not the AI. Every other auto-reply is checked in code before it is sent: prices and totals must match the menu, and offers are held for the owner.
- **Missing facts are asked for, not guessed.** For example, an order is held until the owner says who it is for.

The demo business is Campus Crumb, a campus snack seller. Its customers, sales and payments are synthetic, and paying, posting and ordering are simulated. Supplier pages and map places come from real public sources.

## Built with

| Part | Built with |
|---|---|
| Backend | Java 21: the JDK's own HTTP server, plus SQLite for the demo Shopee shop |
| AI | ILMU API (`ilmu-glm-5.3` for the chat, `ilmu-glm-5.3-flash` for short background jobs) |
| Frontend | Plain HTML, CSS and JavaScript in `web/` |
| Hosting | Firebase Hosting in front of Cloud Run |

## Signing in

| | Google account | Guest |
|---|---|---|
| Starts with | An empty workspace; the first step is adding a business | A fresh copy of the Campus Crumb demo |
| Data | Private to the account and kept | Private to that visit; deleted at sign-out or after an hour without use |
| Tutorial | Once, after the first sign-in | Once at every sign-in |

Google sign-in uses Firebase Authentication. The server checks Google's signature on the sign-in and then uses its own signed cookie. On your own computer, accounts are kept in `.accounts/`.

## Run it locally

You need JDK 21 and Maven.

1. Copy `.env.example` to `.env` and set `ILMU_API_KEY` (from https://console.ilmu.ai/dashboard/keys) and, optionally, `MUSE_API_KEY` for generated post photos (from https://dev.meta.ai). For Google sign-in also set `FIREBASE_PROJECT` and `FIREBASE_API_KEY`.
2. Double-click `run.bat`, or run:

```
mvn package
java -jar target/enterprise-buddy.jar
```

3. Open http://localhost:8090.

Without a key everything works except the AI features. `java -jar target/enterprise-buddy.jar cli po list` runs one toolkit command.

Demo apps: `/whatsapp/`, `/instagram/`, `/linkedin/`, `/shop/` and `/shopee/`.

## How the data connects

```mermaid
flowchart TB
    CH["Customer channels<br/>WhatsApp, Instagram, online shop"]
    SP[("Demo Shopee shop<br/>SQLite")]
    REC["Shop records<br/>products, recipes, sales, stock, expenses"]
    SUP["Supplier research<br/>prices and availability"]

    subgraph BIZ["Business data"]
        ORD["Messages and orders"]
        CUS["Customers and reviews"]
        NEED["Sales and stock results"]
        PO["Purchase orders"]
        MON["Money Flow"]
    end

    CH --> ORD
    SP -->|"buyers and reviews"| CUS
    REC -->|"checked and calculated"| NEED
    SUP -->|"scored"| PO

    ORD -->|"who bought what"| CUS
    ORD -->|"money in"| MON
    NEED -->|"ingredients needed"| PO
    NEED -->|"sales and expenses"| MON
    PO -->|"money out once paid"| MON

    OWN(["Owner"]) -->|"message"| AI["AI agent<br/>read-only"]
    BIZ -->|"live snapshot"| AI
    AI -->|"plan or requested change"| RUN["Java checks it, waits for approval<br/>when needed, then carries it out"]
    RUN -->|"updates"| BIZ
```

- **Orders** build the customer list and bring money in.
- **Sales and stock** decide which ingredients are needed. Together with the supplier scores, they produce the **purchase orders**.
- **Money Flow** collects both sides: what customers paid and what the shop spent.
- **The AI agent** only reads this data. Java makes every change, and the agent's next snapshot reflects it.

## How it works

```
Browser ── Firebase Hosting ── Cloud Run (Java)
                                 ├─ server/   sign-in, pages, /api routes, live updates, saving to Cloud Storage
                                 ├─ agent/    ILMU and Muse clients, agent loop, plans and approvals, small AI jobs
                                 ├─ toolkit/  every calculation: sales, stock, supplier scores, purchase orders
                                 ├─ console/  the owner's app data: orders, customers, money, posts, roadmap
                                 └─ shopee/   the simulated Shopee shop and its agent
```

1. The agent gets `agent_rules.md`, a live snapshot of the business and the owner's message.
2. It can only read: read-only toolkit commands, files under `data/` and `demo/`, and public web pages.
3. It returns an answer or a plan. Java fills in the costs and checks every MYR figure in the reply against the data.
4. After approval Java runs the approved steps from a fixed list and verifies the result.

`docs/DEMO_CHANNELS_API.md` explains how another demo app can send messages in.

## Tests

`mvn test` checks the calculations against independently recorded results, the agent loop against a local stand-in for the ILMU API, the safety rules, sign-in, that accounts stay separate, and that data survives a restart.
