FROM node:22-alpine

WORKDIR /app

COPY package.json ./
COPY server.js ./

RUN chown -R node:node /app

USER node

ENV PORT=8082
EXPOSE 8082

CMD ["node", "server.js"]
