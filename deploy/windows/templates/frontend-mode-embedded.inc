# MRR frontend mode: embedded
# 缓存头统一由 nginx.conf 的 $mrr_frontend_cache_control 下发，隐藏上游同名头避免重复。
proxy_hide_header Cache-Control;
proxy_pass http://mrr_backend;
include {{MRR_URI_ROOT}}/config/nginx/proxy.inc;
