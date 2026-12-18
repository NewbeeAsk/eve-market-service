# План: секрети, CI/CD на GitHub і автодеплой гілки `prod` на AWS

Дата: 2026-12-17. Пов'язані документи: `Roadmap.md` (дні 6, 9–10, 15–17), `2026-12-17-aws-free-tier-assessment.md`.

## Що вийде в кінці

```
feature-гілка ──PR──▶ main ──PR "release"──▶ prod
                       │                       │
                  CI: тести              CI: тести → образ у ECR → деплой на EC2
                  (кожен push і PR)      → фронт у S3 + CloudFront → smoke-тест
```

- `main` — робоча гілка. Кожен push і кожен PR проганяє тести бекенду, фронтенду і збірку Docker-образів.
- `prod` — те, що зараз на AWS. Сюди потрапляє лише merge з `main` через PR. Push у `prod` автоматично деплоїть.
- Секрети живуть у GitHub (Secrets / Variables), до AWS GitHub ходить через OIDC-роль без ключів.
- На сервері паролі лежать у SSM Parameter Store, а в Git — нічого.

---

## Крок 0. Аудит чутливих даних (зроблено 2026-12-17)

**Що знайдено.** Єдиний секрет у репозиторії: пароль локальної БД, у 6 місцях:

| Файл | Що було |
|---|---|
| `deployment/docker-compose.yml` | `POSTGRES_PASSWORD` і `SPRING_DATASOURCE_PASSWORD` відкритим текстом |
| `backend/src/main/resources/application.properties` | пароль як значення за замовчуванням для `DB_PASSWORD` |
| `backend/src/test/resources/application.properties` | `spring.datasource.password` відкритим текстом |
| `HubColumnDdlMigrationIntegrationTest`, `SyncRunReconcilerApplicationReadyIntegrationTest` | константа `DB_PASSWORD` |

Ключів AWS, токенів, приватних ключів, `.env`-файлів в історії Git не знайдено. ESI API-ключа немає: бекенд використовує лише публічні ендпоінти. Якщо колись знадобиться EVE SSO (дані персонажа), `client_id` / `client_secret` підуть тим самим шляхом, що й `DB_PASSWORD`.

Усі запити до ESI мають заголовок `User-Agent` зі змінної `ESI_USER_AGENT` (за замовчуванням `EveMarketService`). CCP просить вказувати назву застосунку й контакт; контактом ставимо адресу репозиторію, щоб не світити пошту.

**Що змінено (не закомічено):**
- Пароль, користувач і URL БД читаються тільки зі змінних середовища: `DB_URL`, `DB_USERNAME`, `DB_PASSWORD` (тести: ще `TEST_DB_URL`). `DB_PASSWORD` не має дефолту: без нього застосунок не стартує, а не мовчки бере старий пароль.
- Локально значення лежать у `deployment/.env` (у `.gitignore`). Шаблон — `deployment/.env.example` (комітиться, без справжніх значень).
  - `docker compose` читає `deployment/.env` сам.
  - Бекенд і тести, запущені з `backend/` (mvnw, IntelliJ), підтягують той самий файл через `spring.config.import=optional:file:../deployment/.env[.properties]`.
  - Raw-JDBC тести беруть значення через `TestDatabase` (спершу env, потім `.env`).
- `docker compose` падає з зрозумілою помилкою, якщо `DB_PASSWORD` не задано.
- Порт Postgres тепер `127.0.0.1:5432` — доступний з твого комп'ютера, але не з мережі.
- Новий кореневий `.gitignore`: `.env`, `.env.*`, крім `.env.example`.

**Історія Git.** Старий пароль і особисті email-адреси авторів були в історії комітів старого приватного репозиторію. Тому публічний репозиторій створено заново з одним початковим комітом від імені `NewbeeAsk` з noreply-адресою GitHub: старої історії в ньому немає. Правило: **на AWS пароль новий, згенерований** (`openssl rand -base64 24`), і ніде не повторює старий.

---

## Крок 1. Рішення перед стартом: тариф GitHub

Репозиторій приватний. На безкоштовному GitHub Free для **приватних** репозиторіїв:
- **недоступні Environments** (environment secrets, обмеження "деплоїти лише з `prod`", ручне підтвердження деплою);
- **не працює захист гілок** (branch protection / rulesets): заборона прямого push у `prod`, обов'язкові зелені тести перед merge.

Repository secrets і variables та самі Actions (2000 хв/міс) доступні й на Free. Перевір актуальні умови в документації GitHub на момент налаштування.

Рішення 2026-12-17: лишаємося на **GitHub**. Репозиторій робимо **публічним** (новий репозиторій з одним початковим комітом, див. крок 0), тож Environments і захист гілок безкоштовні. GitLab Free розглядали (захищені гілки й protected variables там безкоштовні), але відмовилися: GitHub Actions частіше трапляється у вакансіях, план і роадмап уже під нього, а на GitLab Free лише ~400 хв CI на місяць.

Лишається вибрати варіант:

| Варіант | Ціна | Що отримуєш |
|---|---|---|
| **A. GitHub Pro** (рекомендую) | $4/міс | Environments + захист гілок у приватному репо. План нижче написаний під нього |
| B. Зробити репо публічним | $0 | Те саме, що A. Код стає відкритим (секретів у ньому вже немає), добре для портфоліо |
| C. Лишити Free і приватний | $0 | Секрети на рівні репозиторію, захист гілки лише дисципліною. Деплой-job додатково перевіряє `if: github.ref == 'refs/heads/prod'` |

---

## Крок 2. Підготовка репозиторію (код, ще до GitHub)

1. Закомітити зміни кроку 0 (пароль у env).
2. Прибрати з Git випадково закомічений gitlink `.claude/worktrees/eve-031-item-snapshot-redesign` (`git rm --cached`), додати `.claude/worktrees/` у `.gitignore`.
3. CORS: зараз `@CrossOrigin` дозволяє будь-яке джерело. Винести дозволені origin-и в змінну `CORS_ALLOWED_ORIGINS` (локально `http://localhost:3000`, на проді — домен CloudFront). Окрема маленька задача.
4. Прибрати застарілий рядок `version: '3.8'` з `docker-compose.yml` (compose пише warning).
5. Створити `deployment/docker-compose.prod.yml` для EC2:
   - бекенд з образу ECR `${ECR_REGISTRY}/eve-backend:${IMAGE_TAG}` (без `build:`);
   - **без** Postgres (база — RDS), **без** фронтенду (фронт — S3 + CloudFront);
   - змінні `DB_URL`, `DB_USERNAME`, `DB_PASSWORD`, `CORS_ALLOWED_ORIGINS`, `ESI_USER_AGENT` з `/opt/eve/.env` на сервері;
   - логи через `awslogs` у CloudWatch (Roadmap, день 12).
6. Створити `deployment/aws/deploy.sh` — скрипт, який виконується **на EC2** (див. крок 6).
7. Перевірити локально, що все зелене: `./mvnw -B verify` у `backend/`, `CI=true npm test -- --watchAll=false` і `npm run build` у `frontend`.

**Готово, коли:** `git grep -i password` не показує жодного справжнього значення, тести зелені.

---

## Крок 3. CI на `main`: тести на кожен push і PR

Файл `.github/workflows/ci.yml`. Його також викликає деплой (`workflow_call`), щоб тести на `prod` були тими самими.

```yaml
name: CI

on:
  push:
    branches: [main, prod]
  pull_request:
    branches: [main, prod]
  workflow_call:

permissions:
  contents: read

concurrency:
  group: ci-${{ github.ref }}
  cancel-in-progress: true

jobs:
  backend:
    runs-on: ubuntu-latest
    services:
      postgres:
        image: postgres:17.2
        env:
          POSTGRES_USER: postgres
          POSTGRES_PASSWORD: ${{ secrets.CI_DB_PASSWORD }}
          POSTGRES_DB: eve_db_test
        ports: ["5432:5432"]
        options: >-
          --health-cmd "pg_isready -U postgres -d eve_db_test"
          --health-interval 5s --health-timeout 5s --health-retries 10
    env:
      DB_USERNAME: postgres
      DB_PASSWORD: ${{ secrets.CI_DB_PASSWORD }}
      TEST_DB_URL: jdbc:postgresql://localhost:5432/eve_db_test
    defaults:
      run:
        working-directory: backend
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-java@v4
        with:
          distribution: temurin
          java-version: "17"
          cache: maven
      - run: ./mvnw -B verify
      - if: failure()
        uses: actions/upload-artifact@v4
        with:
          name: surefire-reports
          path: backend/target/surefire-reports

  frontend:
    runs-on: ubuntu-latest
    defaults:
      run:
        working-directory: frontend
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-node@v4
        with:
          node-version: "20"
          cache: npm
          cache-dependency-path: frontend/package-lock.json
      - run: npm ci --legacy-peer-deps
      - run: npm test -- --watchAll=false
        env:
          CI: "true"
      - run: npm run build

  docker:
    runs-on: ubuntu-latest
    needs: [backend, frontend]
    steps:
      - uses: actions/checkout@v4
      - run: docker build -t eve-backend:ci backend
      - run: docker build -t eve-frontend:ci frontend
```

Кроки:
1. GitHub → Settings → Secrets and variables → Actions → **Repository secret** `CI_DB_PASSWORD` = будь-який випадковий рядок. Це пароль одноразової бази в CI, не продовий.
2. Закомітити `ci.yml` у `main`, push.
3. Actions → перевірити, що всі три job-и зелені. Якщо `backend` падає — скачати артефакт `surefire-reports`.
4. Тести не ходять у справжній ESI (сід і прогрів вимкнені в тестовому `application.properties`, ESI-клієнт тестується на локальному HTTP-сервері), тож CI не залежить від ESI.

**Готово, коли:** push у `main` запускає CI і він зелений, приблизно за 5–8 хвилин.

---

## Крок 4. Гілки і правила

1. Створити `prod` з поточного `main`: `git switch -c prod main && git push -u origin prod`, повернутися на `main`.
2. Settings → Rules → Rulesets (або Branches → Branch protection), для **`main`**:
   - Require status checks to pass: `backend`, `frontend`, `docker`;
   - Block force pushes. PR для `main` не обов'язковий (працюєш сам), але можна ввімкнути.
3. Для **`prod`**:
   - Require a pull request before merging (merge тільки з `main`);
   - Require status checks to pass: `backend`, `frontend`, `docker`;
   - Block force pushes, restrict deletions.
4. Процес релізу: GitHub → New pull request `prod ← main` → назва "Release YYYY-MM-DD" → дочекатися зелених перевірок → **Merge** (звичайний merge commit, не squash, щоб історії гілок не розходилися).

**Готово, коли:** прямий `git push origin prod` відхиляється, а PR `main → prod` проходить.

---

## Крок 5. AWS: що має існувати до першого автодеплою

Це дні Roadmap 1–17. Мінімальний набір (регіон `eu-central-1`):

| Ресурс | Навіщо | Roadmap |
|---|---|---|
| EC2 (Amazon Linux 2023, Docker + compose plugin, AWS CLI, SSM Agent) | бекенд у контейнері | дні 2–4 |
| RDS PostgreSQL `db.t4g.micro`, Public access: No, SG лише з SG EC2 | база | день 5 |
| SSM Parameter Store `/eve/prod/DB_URL`, `/eve/prod/DB_USERNAME`, `/eve/prod/DB_PASSWORD` (SecureString), `/eve/prod/CORS_ALLOWED_ORIGINS`, `/eve/prod/ESI_USER_AGENT` | конфіг сервера | день 6 |
| IAM-роль EC2: `ssm:GetParametersByPath` на `/eve/prod/*`, `kms:Decrypt`, `ecr:GetAuthorizationToken` + pull з репо `eve-backend`, `AmazonSSMManagedInstanceCore`, CloudWatch Logs | сервер без ключів | дні 6, 12, 15 |
| ECR репозиторій `eve-backend` (lifecycle: тримати 10 останніх образів) | образи бекенду | день 15 |
| S3 бакет фронту (приватний) + CloudFront з OAC, SPA-фолбек 403/404 → `/index.html` | фронт | дні 9–10 |
| CloudFront: друге джерело `/market/*` → EC2 (або CORS) | фронт ходить на API | день 10 |
| IAM OIDC provider `token.actions.githubusercontent.com` | GitHub без ключів | день 16 |
| IAM-роль `github-deploy-eve` (див. нижче) | права деплою | день 16 |

**Trust policy ролі `github-deploy-eve`** — взяти роль може лише гілка `prod` (або environment `production`) твого репозиторію:

```json
{
  "Effect": "Allow",
  "Principal": { "Federated": "arn:aws:iam::<ACCOUNT_ID>:oidc-provider/token.actions.githubusercontent.com" },
  "Action": "sts:AssumeRoleWithWebIdentity",
  "Condition": {
    "StringEquals": {
      "token.actions.githubusercontent.com:aud": "sts.amazonaws.com",
      "token.actions.githubusercontent.com:sub": "repo:NewbeeAsk/Eve_service:environment:production"
    }
  }
}
```

Варіант C (без Environments): `sub` = `repo:NewbeeAsk/Eve_service:ref:refs/heads/prod`.

**Permissions policy ролі** (least privilege):
- ECR: `ecr:GetAuthorizationToken` (на `*`), push-дії лише на репо `eve-backend`;
- SSM: `ssm:PutParameter` лише на `/eve/prod/*`; `ssm:SendCommand` лише на інстанс EC2 і документ `AWS-RunShellScript`; `ssm:GetCommandInvocation`;
- S3: `s3:ListBucket`, `s3:PutObject`, `s3:DeleteObject` лише на бакет фронту;
- CloudFront: `cloudfront:CreateInvalidation` лише на свій distribution.

**Перше заповнення RDS:** `pg_dump` локальної `eve_db` → `pg_restore` у RDS з EC2 (Roadmap, день 5). Або нічого не переносити: бекенд сам засіє item master і зробить синк за розкладом.

**Готово, коли:** вручну з EC2 `docker compose -f docker-compose.prod.yml up -d` піднімає бекенд, що працює з RDS.

---

## Крок 6. Секрети і змінні в GitHub

Settings → Environments → **New environment `production`**:
- Deployment branches: **Selected branches → `prod`**;
- (необов'язково) Required reviewers: ти сам — тоді кожен деплой чекає кнопки "Approve".

**Environment secrets** (`production`):

| Назва | Значення |
|---|---|
| `DB_PASSWORD` | новий пароль RDS |

**Environment variables** (`production`) — не секретні, але різні для оточень:

| Назва | Приклад |
|---|---|
| `AWS_REGION` | `eu-central-1` |
| `AWS_DEPLOY_ROLE_ARN` | `arn:aws:iam::<ACCOUNT_ID>:role/github-deploy-eve` |
| `ECR_REPOSITORY` | `eve-backend` |
| `EC2_INSTANCE_ID` | `i-0123...` |
| `DB_URL` | `jdbc:postgresql://<rds-endpoint>:5432/eve_db` |
| `DB_USERNAME` | `eve_app` |
| `CORS_ALLOWED_ORIGINS` | `https://xxxx.cloudfront.net` |
| `ESI_USER_AGENT` | `EveMarketService/1.0 (+https://github.com/<owner>/<repo>)` — назва застосунку і контакт для CCP. Адреса репозиторію замість пошти |
| `API_BASE_URL` | `https://xxxx.cloudfront.net` (якщо `/market/*` іде через CloudFront) або адреса EC2 |
| `FRONTEND_BUCKET` | `eve-frontend-<suffix>` |
| `CLOUDFRONT_DISTRIBUTION_ID` | `E1ABC...` |

**Як секрет доходить до сервера.** GitHub — головне джерело, SSM — копія для сервера:
1. Деплой-job кладе значення в SSM: `aws ssm put-parameter --name /eve/prod/DB_PASSWORD --type SecureString --value "$DB_PASSWORD" --overwrite` (з `env:`, не в тексті команди).
2. На EC2 `deploy.sh` читає `/eve/prod/*` через роль інстансу у файл `/opt/eve/.env` з правами `600`.
3. Секрет **ніколи** не передається параметром у `ssm send-command`: параметри команд видно в історії SSM.

Змінив пароль у GitHub → наступний деплой оновить SSM і перезапустить контейнер. Пароль самої RDS при цьому треба змінити окремо (`aws rds modify-db-instance --master-user-password` або `ALTER USER`), до деплою.

---

## Крок 7. Скрипт на сервері `deployment/aws/deploy.sh`

Кладеться на EC2 у `/opt/eve/` разом з `docker-compose.prod.yml` (user data при створенні EC2 або `git pull` репо). Виконується через SSM Run Command з аргументом — тегом образу.

```bash
#!/usr/bin/env bash
set -euo pipefail
IMAGE_TAG="${1:?usage: deploy.sh <image-tag>}"
cd /opt/eve

REGION=$(curl -s -H "X-aws-ec2-metadata-token: $(curl -s -X PUT http://169.254.169.254/latest/api/token \
  -H 'X-aws-ec2-metadata-token-ttl-seconds: 60')" http://169.254.169.254/latest/meta-data/placement/region)
ACCOUNT_ID=$(aws sts get-caller-identity --query Account --output text)
ECR_REGISTRY="$ACCOUNT_ID.dkr.ecr.$REGION.amazonaws.com"

# Секрети з SSM -> .env (тільки root може читати)
umask 077
aws ssm get-parameters-by-path --path /eve/prod --with-decryption --region "$REGION" \
  --query 'Parameters[].[Name,Value]' --output text \
  | awk -F'\t' '{ sub("^/eve/prod/", "", $1); print $1 "=" $2 }' > .env.new
printf 'ECR_REGISTRY=%s\nIMAGE_TAG=%s\n' "$ECR_REGISTRY" "$IMAGE_TAG" >> .env.new
mv .env.new .env

aws ecr get-login-password --region "$REGION" | docker login --username AWS --password-stdin "$ECR_REGISTRY"
docker compose -f docker-compose.prod.yml pull
docker compose -f docker-compose.prod.yml up -d --remove-orphans

# Чекаємо, поки бекенд відповідає (до 3 хв: старт + reconcile item master)
for i in $(seq 1 36); do
  curl -fsS http://localhost:8080/market/hubs > /dev/null && { echo "deployed $IMAGE_TAG"; break; }
  sleep 5
  [ "$i" = 36 ] && { echo "backend did not become healthy"; exit 1; }
done
echo "$IMAGE_TAG" > last-good-tag
docker image prune -f
```

---

## Крок 8. Деплой-воркфлоу на push у `prod`

Файл `.github/workflows/deploy.yml`:

```yaml
name: Deploy to AWS

on:
  push:
    branches: [prod]
  workflow_dispatch:
    inputs:
      image_tag:
        description: "Rollback: існуючий тег образу (commit SHA). Порожньо = збирати з поточного prod"
        required: false

permissions:
  contents: read
  id-token: write   # OIDC -> AWS

concurrency:
  group: deploy-production
  cancel-in-progress: false   # ніколи не обривати деплой посередині

jobs:
  test:
    if: ${{ !inputs.image_tag }}
    uses: ./.github/workflows/ci.yml
    secrets: inherit

  backend:
    needs: test
    if: ${{ always() && (needs.test.result == 'success' || inputs.image_tag) }}
    runs-on: ubuntu-latest
    environment: production
    outputs:
      image_tag: ${{ steps.tag.outputs.tag }}
    steps:
      - uses: actions/checkout@v4
      - id: tag
        run: echo "tag=${{ inputs.image_tag || github.sha }}" >> "$GITHUB_OUTPUT"
      - uses: aws-actions/configure-aws-credentials@v4
        with:
          role-to-assume: ${{ vars.AWS_DEPLOY_ROLE_ARN }}
          aws-region: ${{ vars.AWS_REGION }}
      - id: ecr
        uses: aws-actions/amazon-ecr-login@v2
      - name: Build and push image
        if: ${{ !inputs.image_tag }}
        env:
          IMAGE: ${{ steps.ecr.outputs.registry }}/${{ vars.ECR_REPOSITORY }}:${{ steps.tag.outputs.tag }}
        run: |
          docker build -t "$IMAGE" backend
          docker push "$IMAGE"
      - name: Sync server config to SSM
        env:
          DB_PASSWORD: ${{ secrets.DB_PASSWORD }}
        run: |
          put() { aws ssm put-parameter --name "/eve/prod/$1" --type "$2" --value "$3" --overwrite > /dev/null; }
          put DB_URL String "${{ vars.DB_URL }}"
          put DB_USERNAME String "${{ vars.DB_USERNAME }}"
          put CORS_ALLOWED_ORIGINS String "${{ vars.CORS_ALLOWED_ORIGINS }}"
          put ESI_USER_AGENT String "${{ vars.ESI_USER_AGENT }}"
          put DB_PASSWORD SecureString "$DB_PASSWORD"
      - name: Deploy on EC2 via SSM Run Command
        run: |
          CMD_ID=$(aws ssm send-command \
            --instance-ids "${{ vars.EC2_INSTANCE_ID }}" \
            --document-name AWS-RunShellScript \
            --parameters 'commands=["/opt/eve/deploy.sh ${{ steps.tag.outputs.tag }}"]' \
            --query Command.CommandId --output text)
          aws ssm wait command-executed --command-id "$CMD_ID" --instance-id "${{ vars.EC2_INSTANCE_ID }}" || true
          aws ssm get-command-invocation --command-id "$CMD_ID" --instance-id "${{ vars.EC2_INSTANCE_ID }}" \
            --query '[Status,StandardOutputContent,StandardErrorContent]' --output text
          STATUS=$(aws ssm get-command-invocation --command-id "$CMD_ID" \
            --instance-id "${{ vars.EC2_INSTANCE_ID }}" --query Status --output text)
          test "$STATUS" = "Success"

  frontend:
    needs: backend
    if: ${{ always() && needs.backend.result == 'success' }}
    runs-on: ubuntu-latest
    environment: production
    defaults:
      run:
        working-directory: frontend
    steps:
      - uses: actions/checkout@v4
      - uses: actions/setup-node@v4
        with:
          node-version: "20"
          cache: npm
          cache-dependency-path: frontend/package-lock.json
      - run: npm ci --legacy-peer-deps && npm run build
      - name: Bake runtime API URL into env-config.js
        env:
          API_BASE_URL: ${{ vars.API_BASE_URL }}
        run: envsubst '${API_BASE_URL}' < build/env-config.js > build/env-config.tmp && mv build/env-config.tmp build/env-config.js
      - uses: aws-actions/configure-aws-credentials@v4
        with:
          role-to-assume: ${{ vars.AWS_DEPLOY_ROLE_ARN }}
          aws-region: ${{ vars.AWS_REGION }}
      - name: Upload to S3
        run: |
          aws s3 sync build "s3://${{ vars.FRONTEND_BUCKET }}" --delete \
            --exclude index.html --exclude env-config.js \
            --cache-control "public,max-age=31536000,immutable"
          aws s3 cp build/index.html "s3://${{ vars.FRONTEND_BUCKET }}/index.html" --cache-control "no-cache"
          aws s3 cp build/env-config.js "s3://${{ vars.FRONTEND_BUCKET }}/env-config.js" --cache-control "no-store"
      - run: aws cloudfront create-invalidation --distribution-id "${{ vars.CLOUDFRONT_DISTRIBUTION_ID }}" --paths "/index.html" "/env-config.js"

  smoke:
    needs: frontend
    runs-on: ubuntu-latest
    environment: production
    steps:
      - run: curl -fsS "${{ vars.API_BASE_URL }}/market/hubs"
```

Примітки:
- Образ тегується SHA коміту: завжди видно, що саме на проді, і є до чого відкотитися.
- `cancel-in-progress: false` — новий деплой чекає, поки попередній закінчиться.
- Синк за розкладом (00/06/12/18 UTC) переживе перезапуск: незавершений `sync_run` позначить `SyncRunReconciler`. Але краще не деплоїти за кілька хвилин до 00/06/12/18 UTC.

---

## Крок 9. Перший реліз

1. `main` зелений → PR `prod ← main` → merge.
2. Actions → "Deploy to AWS": `test` → `backend` → `frontend` → `smoke`. Якщо на environment стоїть Required reviewers — натиснути Approve.
3. Перевірити:
   - CloudFront URL відкриває сайт, дашборд і Appraisal мають дані;
   - CloudWatch Logs: бекенд стартував, reconcile item master пройшов;
   - після найближчого синку за розкладом у логах "Sync completed" для всіх 5 хабів.
4. В IAM → Roles → `github-deploy-eve` → Last activity: роль брав саме GitHub, і в GitHub Secrets немає жодного AWS-ключа.

---

## Крок 10. Відкат

- **Швидко (хвилина):** Actions → "Deploy to AWS" → Run workflow → `image_tag` = SHA попереднього вдалого релізу (видно в історії деплоїв або в ECR). Збирання і тести пропускаються, сервер підтягує старий образ.
- **Правильно (після):** `git revert` поганого коміту в `main` → новий PR `prod ← main`.
- Міграції схеми: з eve-046 схему веде Flyway (`backend/src/main/resources/db/migration`), а Hibernate лише перевіряє її (`ddl-auto=validate`). Нова RDS при першому старті проганяє всі міграції з V1. Відкат образу **не відкочує** міграції, тож міграції пишемо сумісними зі старим кодом: спершу лише додаємо колонки й таблиці, а видалення чи перейменування робимо окремим пізнішим релізом, коли код їх уже не використовує.

---

## Чекліст

- [x] 0. Пароль БД винесено в env / `deployment/.env` (не закомічено)
- [ ] 1. Вибрано тариф: Pro / публічне репо / Free
- [ ] 2. Підготовка репо: коміт кроку 0, gitlink `.claude/worktrees`, CORS у env, `docker-compose.prod.yml`, `deploy.sh`
- [ ] 3. `ci.yml` + secret `CI_DB_PASSWORD`, CI зелений на `main`
- [ ] 4. Гілка `prod`, правила для `main` і `prod`
- [ ] 5. AWS: EC2, RDS, SSM, ECR, S3 + CloudFront, OIDC provider, роль `github-deploy-eve`
- [ ] 6. Environment `production`: secret `DB_PASSWORD`, змінні
- [ ] 7. `deploy.sh` на EC2, ручний запуск працює
- [ ] 8. `deploy.yml`
- [ ] 9. Перший реліз `main → prod` пройшов, smoke зелений
- [ ] 10. Відкат перевірено один раз на практиці
