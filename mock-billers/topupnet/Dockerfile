FROM node:22-alpine

WORKDIR /app

COPY package.json ./
COPY server.js ./

RUN chown -R node:node /app

USER node

ENV PORT=8083
EXPOSE 8083

CMD ["node", "server.js"]
