FROM node:22-alpine AS build

WORKDIR /app
COPY package.json package-lock.json* ./
RUN npm ci

COPY . .
RUN npm run build

FROM nginx:alpine

# Apply Alpine security fixes the upstream nginx image has not picked up yet.
RUN apk upgrade --no-cache

COPY --from=build /app/dist /usr/share/nginx/html
# A template: the image's entrypoint writes /etc/nginx/conf.d/default.conf from it at start, with the container's own
# DNS resolvers filled in.
COPY nginx.conf /etc/nginx/templates/default.conf.template
ENV NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1

EXPOSE 80

CMD ["nginx", "-g", "daemon off;"]
