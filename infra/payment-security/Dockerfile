FROM nginx:1.28-alpine
RUN apk add --no-cache openssl curl
COPY proxy-reload.sh /usr/local/bin/proxy-reload.sh
RUN chmod 0555 /usr/local/bin/proxy-reload.sh && mkdir -p /run/payment-security && chmod 0755 /run/payment-security
ENTRYPOINT ["/usr/local/bin/proxy-reload.sh"]
