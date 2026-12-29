ARG NODE_VERSION=24.15.0
FROM node:${NODE_VERSION}-alpine AS docs-build
WORKDIR /app/docs
RUN apk add --no-cache git
COPY VERSION /app/VERSION
COPY backend-repo/examples /app/backend-repo/examples
COPY vitepress-doc/package.json vitepress-doc/package-lock.json ./
RUN npm ci

COPY vitepress-doc/ ./
RUN npm run docs:build

FROM nginx:1.30.8-alpine@sha256:8eb04fe3b385090e9aa02961f77398ad09b6bf33ab07f6669a5bb7acce22c0d3
# Refresh installed packages within the base image's existing Alpine branch.
RUN apk upgrade --no-cache
COPY --from=docs-build /app/docs/.vitepress/dist-user /usr/share/nginx/html/docs
COPY --from=docs-build /app/docs/.vitepress/dist-internal /usr/share/nginx/html/docs/internal
COPY frontend-fantastic-admin/nginx.conf /etc/nginx/conf.d/default.conf
EXPOSE 80
CMD ["nginx", "-g", "daemon off;"]
