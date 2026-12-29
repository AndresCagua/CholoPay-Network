FROM mcr.microsoft.com/playwright:v1.66.1-noble

WORKDIR /acceptance
ENV PLAYWRIGHT_SKIP_BROWSER_DOWNLOAD=1
COPY package.json package-lock.json ./
RUN npm ci --ignore-scripts
COPY acceptance.mjs ./acceptance.mjs
CMD ["npm", "test"]
