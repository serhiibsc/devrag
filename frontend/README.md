# DevRAG Frontend

React + Vite + TypeScript + Tailwind CSS chat UI for the DevRAG API. Consumes the
streaming endpoint `POST /api/query/stream` (SSE over `fetch` + `ReadableStream`).

## Stack

- Vite 8, React 19, TypeScript
- Tailwind CSS v4 (via `@tailwindcss/vite` — no `tailwind.config.js`/PostCSS needed; styles
  enabled by `@import "tailwindcss";` in `src/index.css`)

## Develop

```bash
npm install
npm run dev        # Vite dev server on http://localhost:5173
```

The backend must be running and CORS-allowing this origin (the API default
`CORS_ALLOWED_ORIGIN` is `http://localhost:5173`). See the repo root README.

## Build

```bash
npm run build      # type-check (tsc -b) + production bundle to dist/
npm run preview    # serve the built bundle locally
```

## Environment

Copy `.env.example` to `.env` and adjust if the API is not on the default host:

| Variable | Default | Purpose |
|---|---|---|
| `VITE_API_BASE_URL` | `http://localhost:8080` | Base URL of the DevRAG backend |
