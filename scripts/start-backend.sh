#!/usr/bin/env bash
# Both Web apps and the API. --mini adds the local WeChat simulator and gateway.
set -euo pipefail
cd -P "$(dirname "$0")/.."

if [[ $# -gt 1 || ( $# -eq 1 && $1 != --mini ) ]]; then
  echo '用法：./scripts/start-backend.sh [--mini]' >&2
  exit 1
fi
if [[ $# -eq 0 && -n "${EXAM_GATEWAY_KEY:-}" ]]; then
  echo '已配置网关密钥，请按 backend/README.md 的双入口方式启动。' >&2
  exit 1
fi

for tool in docker mvn npm lsof curl; do
  command -v "$tool" >/dev/null || { echo "缺少启动工具：$tool" >&2; exit 1; }
done

if ! docker info >/dev/null 2>&1; then
  if [[ "$(uname -s)" == Darwin ]] && docker desktop version >/dev/null 2>&1; then
    docker desktop start --timeout 120
  else
    echo '无法连接 Docker，请先启动本机 Docker 服务。' >&2
    exit 1
  fi
fi

listener() { lsof -nP -t -iTCP:"$1" -sTCP:LISTEN || true; }
in_project() {
  [[ "$1" =~ ^[0-9]+$ ]] && lsof -a -p "$1" -d cwd -Fn | grep -Fxq "n$PWD/$2"
}

api_port=8088
if [[ $# -eq 1 ]]; then api_port=8089; fi
api_pid=$(listener "$api_port")
if [[ -n "$api_pid" ]] && ! in_project "$api_pid" backend; then
  echo "$api_port 已被其他服务占用，请检查后重试。" >&2
  exit 1
fi
if [[ $# -eq 1 ]]; then
  if [[ -n "$api_pid" ]]; then
    if [[ -z "$(docker compose --profile gateway ps --all --status running -q gateway)" ]]; then
      echo '8089 已占用，但本项目的双入口网关没有运行。' >&2
      exit 1
    fi
  elif [[ -n "$(listener 8087-8088)" ]]; then
    echo '请先停止占用 8087 或 8088 的旧实例，再启动小程序联调。' >&2
    exit 1
  fi
fi

docker compose up -d --wait --wait-timeout 90 postgres redis

# Each job has its own process group, including npm/Vite and Maven/Java children.
set -m
started=''
gateway=''
cleanup() {
  for pid in $started; do kill -TERM -- "-$pid" 2>/dev/null || true; done
  wait 2>/dev/null || true
  if [[ -n "$gateway" ]]; then docker stop "$gateway" >/dev/null; fi
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM HUP

start_web() {
  local dir=$1 port=$2 pid
  pid=$(listener "$port")
  if [[ -n "$pid" ]]; then
    if ! in_project "$pid" "$dir"; then
      echo "$port 已被其他服务占用，无法启动 $dir。" >&2
      exit 1
    fi
    echo "复用 $dir http://localhost:$port"
    return
  fi
  (
    cd "$dir"
    unset "${!EXAM_@}"
    if [[ ! -x node_modules/.bin/vite ]]; then npm ci; fi
    exec npm run dev -- --host localhost --port "$port" --strictPort --clearScreen false
  ) </dev/null &
  started="$started $!"
}

start_web web-admin 5173
start_web web-exam 5174
if [[ -n "$api_pid" ]]; then
  echo "复用本项目后端 $api_port"
else
  export SPRING_PROFILES_ACTIVE=local
  args="--server.address=127.0.0.1 --server.port=$api_port"
  if [[ $# -eq 1 ]]; then
    EXAM_GATEWAY_KEY="${EXAM_GATEWAY_KEY:-$(openssl rand -base64 32)}"
    export EXAM_GATEWAY_KEY EXAM_WECHAT_MOCK_OPENID=true
    gateway=$(docker compose --profile gateway run --rm --no-deps --service-ports -d gateway)
    args+=" --server.forward-headers-strategy=native --server.tomcat.remoteip.internal-proxies=127[.]0[.]0[.]1"
  fi
  (cd backend && exec mvn spring-boot:run "-Dspring-boot.run.arguments=$args") </dev/null &
  started="$started $!"
fi

probe() {
  curl --noproxy '*' -s --max-time 2 "http://localhost:$1/$2" | grep -Fq "$3"
}

check_jobs() {
  local pid
  for pid in $started; do
    if ! kill -0 "$pid" 2>/dev/null; then
      echo '启动的服务已退出，请检查上方日志。' >&2
      exit 1
    fi
  done
}

# The public gateway blocks health checks. A session request without a token should reach the API.
deadline=$((SECONDS + 180))
until probe 5173 '' /@vite/client && probe 5174 '' /@vite/client &&
      probe 8088 api/v1/actuator/health '"status":"UP"' &&
      { [[ $# -eq 0 ]] || probe 8087 api/v1/auth/session AUTH_SESSION_EXPIRED; }; do
  check_jobs
  if (( SECONDS >= deadline )); then
    echo '等待服务就绪超时，请检查上方日志。' >&2
    exit 1
  fi
  sleep 1
done

echo '项目已就绪。管理后台 http://localhost:5173  考试端 http://localhost:5174'
if [[ $# -eq 1 ]]; then echo '小程序接口 http://127.0.0.1:8087/api/v1'; fi
echo '在项目根目录运行 ./scripts/stop-backend.sh 可停止整个项目并保留数据。'
if [[ -z "$started" ]]; then exit 0; fi
echo '按 Ctrl+C 停止本次启动的服务，保留数据库及原有服务。'
while true; do check_jobs; sleep 2; done
