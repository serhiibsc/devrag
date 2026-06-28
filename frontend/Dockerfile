# Build the Vite/React app, then serve the static bundle with nginx on $PORT (Cloud Run = 8080).
# Build context = frontend/ (see deploy/cloudbuild-ui.yaml). VITE_API_BASE_URL is baked in at build time.
FROM node:20-alpine AS build
WORKDIR /app
COPY package*.json ./
RUN npm ci
COPY . .
ARG VITE_API_BASE_URL
ENV VITE_API_BASE_URL=$VITE_API_BASE_URL
RUN npm run build

FROM nginx:1.27-alpine
COPY nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=build /app/dist /usr/share/nginx/html
EXPOSE 8080
