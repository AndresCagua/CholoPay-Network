FROM node:22-alpine AS build
ARG BANK_API_ORIGIN=http://bank-core:8080
ENV BANK_API_ORIGIN=${BANK_API_ORIGIN}

WORKDIR /app
COPY package.json tsconfig.json next-env.d.ts next.config.mjs ./
COPY app ./app
COPY middleware.ts ./
COPY tests ./tests
RUN npm install --no-audit --no-fund && npm run test && npm run build

FROM node:22-alpine AS runtime
ENV NODE_ENV=production
WORKDIR /app
COPY --from=build /app/.next/standalone ./
COPY --from=build /app/.next/static ./.next/static

CMD ["node", "server.js"]
