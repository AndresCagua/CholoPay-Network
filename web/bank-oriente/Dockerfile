FROM node:22-alpine AS build

WORKDIR /app
COPY package.json tsconfig.json vite.config.ts index.html ./
COPY src ./src
COPY tests ./tests
RUN npm install --no-audit --no-fund && npm run test && npm run build

FROM nginx:1.27-alpine AS runtime
COPY --from=build /app/dist /usr/share/nginx/html
COPY nginx.conf /etc/nginx/conf.d/default.conf
CMD ["nginx", "-g", "daemon off;"]
