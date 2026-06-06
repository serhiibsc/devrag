// Backend base URL (Vite env, falls back to the local API). The SSE consumer lands in Step 6.
export const API_BASE_URL =
  import.meta.env.VITE_API_BASE_URL ?? 'http://localhost:8080'
