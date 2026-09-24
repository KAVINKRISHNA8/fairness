# Cloud Deployment Guide - FairPrice AI

This repository is pre-configured for deployment on free cloud platforms such as **Render**, **Railway**, and **Vercel**.

---

## Architecture Overview
- **Backend**: Spring Boot 3.4 (Java 17) Docker container running on port `8090` (or platform `$PORT`).
- **Frontend**: React 19 + Vite SPA built to static HTML/JS/CSS assets.
- **Database**: Cloud MySQL (Aiven) + MongoDB Analytics.
- **AI Engine**: Google Gemini 3.5 Flash (`gemini-3.5-flash`) with automatic multi-model failover.

---

## Option 1: Deploy with Render (Recommended - 1-Click Blueprint)

Render allows you to deploy both Backend and Frontend under one project using the included `render.yaml`.

### Step 1: Push Code to GitHub
Ensure your repository is up to date:
```bash
git push origin main
```

### Step 2: Create a Blueprint on Render
1. Go to [render.com](https://render.com) and log in.
2. Click **New +** > **Blueprint**.
3. Connect your GitHub repository: `https://github.com/KAVINKRISHNA8/fairness`.
4. Render will detect `render.yaml` and configure two services:
   - `fairprice-backend` (Docker Web Service)
   - `fairprice-frontend` (Static Site)

### Step 3: Set Environment Variables
In the Render dashboard, provide the following environment variables:

#### For `fairprice-backend`:
| Variable | Value | Description |
|---|---|---|
| `MYSQL_URL` | `jdbc:mysql://<aiven-host>:<port>/defaultdb?sslMode=REQUIRED&allowPublicKeyRetrieval=true&serverTimezone=Asia/Kolkata&autoReconnect=true&tcpKeepAlive=true` | Aiven Cloud JDBC URL |
| `MYSQL_USER` | `avnadmin` | MySQL username |
| `MYSQL_PASSWORD` | `<your-aiven-password>` | MySQL password |
| `GEMINI_API_KEY` | `<your-gemini-api-key>` | Google AI Gemini API Key |
| `GEMINI_MODEL` | `gemini-3.5-flash` | Gemini model name |
| `APP_JWT_SECRET` | *(Render generates automatically)* | 256-bit Hex secret key |

#### For `fairprice-frontend`:
| Variable | Value | Description |
|---|---|---|
| `VITE_API_BASE_URL` | `https://fairprice-backend.onrender.com` | Your deployed backend Render URL |

Click **Apply** to deploy both services.

---

## Option 2: Deploy Frontend on Vercel + Backend on Render / Railway

### A. Deploy Backend on Render (Web Service)
1. In Render, select **New +** > **Web Service**.
2. Connect `https://github.com/KAVINKRISHNA8/fairness`.
3. Choose **Docker** environment.
4. Set the environment variables listed above (`MYSQL_URL`, `MYSQL_USER`, `MYSQL_PASSWORD`, `GEMINI_API_KEY`, etc.).
5. Click **Create Web Service**. Note the deployed URL (e.g., `https://fairprice-backend.onrender.com`).

### B. Deploy Frontend on Vercel
1. Go to [vercel.com](https://vercel.com) and click **Add New** > **Project**.
2. Import `https://github.com/KAVINKRISHNA8/fairness`.
3. Configure the project settings:
   - **Root Directory**: `frontend`
   - **Framework Preset**: `Vite`
   - **Build Command**: `npm run build`
   - **Output Directory**: `dist`
4. Under **Environment Variables**, add:
   - `VITE_API_BASE_URL` = `https://fairprice-backend.onrender.com` *(your backend URL)*
5. Click **Deploy**.

---

## Verifying Deployment
Once deployed, verify:
- Backend Health: `https://<your-backend-url>/swagger-ui.html`
- Frontend UI: Visit your Vercel or Render frontend URL.
- Test the AI Assistant widget at the bottom right corner of the UI.
