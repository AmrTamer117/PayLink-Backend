FROM node:22-alpine

WORKDIR /app

COPY package.json ./
COPY server.js ./

RUN chown -R node:node /app

USER node

ENV PORT=8081
EXPOSE 8081

CMD ["node", "server.js"]
