# Enterprise Buddy

Enterprise Buddy is an AI operations partner for students and small businesses in Malaysia. The owner chats with an agent that knows the shop's sales, stock, suppliers, orders and customers, and that can plan the next steps and help carry them out.

- **Try it online:** https://enterprise-buddy.web.app
- **Run it on your computer:** [download EnterpriseBuddy-windows.zip](https://github.com/hongchenzhijin/EnterpriseBuddy/releases/latest/download/EnterpriseBuddy-windows.zip) and follow the steps below
- **Report:** 'G16_T5_EnterpriseBuddy.pdf' is in the root folder

## Run it on your computer

For Windows 10 or 11 (64-bit). There is nothing to install: Java is included.

1. Download [EnterpriseBuddy-windows.zip](https://github.com/hongchenzhijin/EnterpriseBuddy/releases/latest/download/EnterpriseBuddy-windows.zip).
2. Right-click it, choose **Extract All**, and open the extracted `EnterpriseBuddy` folder.
3. Double-click `run.bat`. If Windows shows "Windows protected your PC", choose **More info**, then **Run anyway**.
4. The app opens at http://localhost:8090. Sign up with a user ID and password, or try the demo as a guest.

Keep the black window open while you use the app, and close it to stop.

### Turn the AI on

Everything except the AI works without a key. To use the AI:

1. Get an ILMU API key from https://console.ilmu.ai/dashboard/keys.
2. In the app's folder, open the file `.env` with Notepad. It appears after you run `run.bat` once.
3. Put your key after `ILMU_API_KEY=`, with no spaces, and save.
4. Close the black window and double-click `run.bat` again.

For AI-generated post photos, also set `MUSE_API_KEY` (from https://dev.meta.ai). Never share your `.env` file.

### Run from the source code

You need JDK 21 and Maven.

```
git clone https://github.com/hongchenzhijin/EnterpriseBuddy.git
cd EnterpriseBuddy
mvn package
java -jar target/enterprise-buddy.jar
```

Then open http://localhost:8090. For the AI, copy `.env.example` to `.env` and add your key. On Windows, `run.bat` does all of this after the `cd` line, apart from adding the key.

## Two versions

| | `main` (this branch) | [`cloud`](https://github.com/hongchenzhijin/EnterpriseBuddy/tree/cloud) |
|---|---|---|
| Runs on | Your own computer | The live site (Firebase Hosting and Cloud Run) |
| Sign-in | User ID and password, or guest | Google account, or guest |
| Data | .txt files and plain arrays | CSV and JSON files and Java Collections |

Both use SQLite for the simulated Shopee shop. The branches are separate versions and are never merged, so a change to one must be copied to the other.

On this version, accounts are kept in `.accounts/` on your computer, and there is no password reset. A guest's data is deleted at sign-out or after an hour without use.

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

## Where the coding rules are met

| Rule | Where |
|---|---|
| Plain arrays with counters | `server/Accounts.java` (`Account[] accounts`, `accountCount`) and the `arrays/` package: `Seq` (list), `Dict` (lookup by key), `Bag` (no repeats). No List, Map, Set or Queue class is used in `src/main` |
| Inheritance and polymorphism | `console/ReorderRule.java` (abstract) with `LowStockRule`, `WeeklyRule`, `IntervalRule` and `UnknownRule`, which each override `due()` |
| Custom exceptions | `server/AccountException.java` (abstract) with `InvalidSignUpException`, `UserIdTakenException`, `WrongLoginException` and `TooManyAttemptsException`; caught in `Server.handle()` |
| Data in .txt files | `util/Lines.java` and `util/Disk.java`. Only the simulated Shopee shop uses SQLite |
| Frontend connection | The pages in `web/` call the Java server over HTTP (`server/Server.java`, `server/Routes.java`) |

## Data files

| File | Format | Example line |
|---|---|---|
| `.accounts/users.txt` | user_id,salt,password hash,created_at | `aisha,035a0f...,186a82...,2026-12-08T14:43:12+08:00` |
| `data/sample/sales.txt` | column names on line 1, then one sale on each line | `S-0001,O-2026-09-01-01,2026-09-01,P001,6,5.00,0.00,completed` |
| `data/workspace/sales_log.txt` | one record on each line, name=value with `\|` between | `[]\|id=Se47d51\|item=Kuih lapis\|qty=4\|price=1.5` |
| `data/workspace/automations.txt` | the same, with the kind of record first | `rules[]\|id=R2\|material=Flour\|trigger.type=schedule\|enabled=true` |

Each account has its own copy of `data/workspace/` in `.accounts/accounts/`.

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
Browser ── Java server on your computer
           ├─ server/   sign-in, pages, /api routes, live updates
           ├─ agent/    ILMU and Muse clients, agent loop, plans and approvals, small AI jobs
           ├─ toolkit/  every calculation: sales, stock, supplier scores, purchase orders
           ├─ console/  the owner's app data: orders, customers, money, posts, roadmap
           ├─ shopee/   the simulated Shopee shop and its agent
           ├─ arrays/   lists and lookups built on plain arrays
           └─ util/     .txt files, JSON and settings
```

1. The agent gets `agent_rules.md`, a live snapshot of the business and the owner's message.
2. It can only read: read-only toolkit commands, files under `data/` and `demo/`, and public web pages.
3. It returns an answer or a plan. Java fills in the costs and checks every MYR figure in the reply against the data.
4. After approval Java runs the approved steps from a fixed list and verifies the result.

`docs/DEMO_CHANNELS_API.md` explains how another demo app can send messages in.

## Tests

`mvn test` checks the calculations against independently recorded results, the agent loop against a local stand-in for the ILMU API, the safety rules, sign-up and log-in, the .txt format, and that accounts stay separate.

## Make a new release

Raise `<version>` in `pom.xml` and push to `main`. GitHub runs the tests, builds the zip and publishes it.
