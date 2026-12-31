# obs-budget-service

Бюджет компанії: статті, правила, місячний план, факт із проведених банком рухів і попередження про перевищення. **Сервіс лише попереджає:** він не рухає грошей і не може зупинити платіж.

Java 25, Spring Boot 4.0.11, PostgreSQL 18 (схема `budget`), Kafka, gRPC з mTLS, TLS 1.3 з `X25519MLKEM768`. HTTP `8107`, gRPC-сервера немає.

## Звідки дані

- **Факт** — події `obs.payment.account-operations.v1` від payment-service, ті самі, що й для виписки. Повтор події нічого не змінює. Зіпсовану подію пропущено із записом у журнал: її копію тримає карантин виписки.
- **У дорозі** — підписані платежі, які банк ще не провів: `PaymentBudgetService.ListBudgetPayments`.
- **Перекази між власними рахунками** не є витратою чи доходом. Їх видно за IBAN: номери рахунків сервіс дочитує з Account після першої події. Доки номер невідомий, переказ рахується звичайним рухом.

**Історія.** Топік зберігає 30 днів, тому під час першого запуску факт починається приблизно за місяць до нього. `factsFrom` у звіті показує перший відомий день: раніше даних немає, а не нуль.

## Маршрути `/api/v1/budgets`

| Метод | Що робить | Право |
|---|---|---|
| `GET /articles`, `GET /rules`, `GET /plans/{YYYY-MM}` | Статті, правила, план | `BUDGETS_READ/READ` |
| `POST /articles`, `PUT /articles/{id}` | `{code, name, kind}`; `{expectedRevision, name, archived}` | `BUDGETS_MANAGE/MANAGE` |
| `PUT /rules` | `{expectedRevision, rules, applyFrom}` — весь список за порядком | `BUDGETS_MANAGE/MANAGE` |
| `PUT /plans/{month}`, `POST /plans/{month}/copy?from=` | `{expectedRevision, items: [{articleId, currency, amountMinor}]}`; копія лише в порожній місяць | `BUDGETS_MANAGE/MANAGE` |
| `GET /report?month=` | План, факт, у дорозі, залишок, `over` | `BUDGETS_READ/READ` |
| `GET /companies/report?month=&companyIds=` | Те саме за всіма компаніями людини | `BUDGETS_READ/READ` у кожній |
| `POST /check` | `{paymentIds}` або `{payments}`: чи вийдуть платежі за план | `BUDGETS_READ/READ` |
| `GET /operations?month=&articleId=&withoutArticle=&pageToken=&size=` | Рухи зі статтями | `BUDGETS_READ/READ` + `ACCOUNTS_READ` на рахунок |
| `PUT`, `DELETE /operations/{id}/article` | Призначити статтю вручну; повернути правилам | `BUDGETS_MANAGE/MANAGE` + `ACCOUNTS_READ` на рахунок |

Суми — цілі числа в мінорних одиницях; валюти не додаються одна до одної.

## Правила

- Нова компанія отримує 11 статей і одне правило: рахунки Держказначейства (код банку `899998`) — «Податки та збори».
- Критерії: `iban`, `bankCode`, `taxId`, `phrase` (у назві контрагента чи призначенні, від 3 символів, без урахування регістру). Усі заповнені мають збігтися. Діє перше правило зі списку.
- Правило витратної статті не бере надходжень, і навпаки. Архівна стаття нових рухів не отримує.
- Нові правила перераховують рухи поточного місяця або від `applyFrom` (до 12 місяців тому). Стаття, призначена вручну, не змінюється.
- Рухи без статті видно у звіті рядком без `code`.

## Попередження

`POST /check` групує платежі за місяцем, статтею та валютою. `warning`: `OVER_BUDGET` (з `overByMinor`), `NO_PLAN`, `NO_ARTICLE`, `NONE`. Уже підписаний платіж не рахується двічі. `skipped` — невідомі платежі та перекази на власні рахунки. Платіж із минулою датою відноситься до поточного місяця.

Коли payment-service недоступний, звіт і перевірка введених платежів працюють без суми «у дорозі»: `pendingComplete: false`.

## Доступ

**Звіт підсумовує рухи всіх рахунків компанії, також прихованих від людини.** Тому типово права бюджету має лише OWNER. Самі рухи показуються лише за видимими рахунками; `hiddenAccounts` каже, скільки рахунків приховано.

У зведенні компаній статті зіставляються за `code`. Перекази між показаними компаніями не рахуються.

## Налаштування

| Змінна | Значення |
|---|---|
| `BUDGET_DB_URL`, `BUDGET_DB_USERNAME`, `BUDGET_DB_PASSWORD` | PostgreSQL |
| `BUDGET_KAFKA_BOOTSTRAP_SERVERS`, `BUDGET_KAFKA_SECURITY_PROTOCOL`, `BUDGET_CONSUMER_GROUP` | Kafka; група `obs-budget-operations-v1`. За замовчуванням `SSL` із сертифікатом сервісу; відкритий брокер лише з профілем `dev`, `test` або `local` |
| `BUDGET_AUTH_ADDRESS`, `_ACCESS_ADDRESS`, `_ACCOUNT_ADDRESS`, `_PAYMENT_ADDRESS` | Сусідні сервіси |
| `BUDGET_DEPENDENCY_TLS_CERTIFICATE`, `_PRIVATE_KEY`, `_CA` | Клієнтський сертифікат, identity `budget` |
| `BUDGET_HTTP_PORT`, `BUDGET_OPERATIONS_ENABLED`, `BUDGET_ACCOUNTS_INTERVAL` | `8107`, `true`, `PT10S` |

У сусідів identity `budget` додайте до `AUTH_SESSION_READERS`, `ACCESS_RESOURCE_CALLERS`, `ACCESS_PROFILE_READERS`, `ACCOUNT_READERS` і `PAYMENT_BUDGET_READERS`. Gateway — `GATEWAY_BUDGET_URI`.

## Перевірка

`scripts/verify.sh` встановлює сусідні контракти й запускає всі тести; потрібні JDK 25.0.5+ і Docker.
