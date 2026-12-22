FROM node:22-alpine AS dependencias
WORKDIR /app
COPY package.json ./
RUN npm install --ignore-scripts
FROM dependencias AS compilacion
COPY tsconfig.json ./
COPY src ./src
RUN npm run build
FROM compilacion AS runtime
ENV NODE_ENV=production
RUN npm prune --omit=dev
USER node
CMD ["node","dist/worker.js"]
