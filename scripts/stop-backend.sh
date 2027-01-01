#!/usr/bin/env bash
# Stop local services for this checkout without removing data volumes.
set -euo pipefail
cd -P "$(dirname "$0")/.."

if [[ $# -ne 0 ]]; then
  echo '用法：./scripts/stop-backend.sh' >&2
  exit 1
fi
for tool in lsof ps docker; do
  command -v "$tool" >/dev/null || { echo "缺少停止工具：$tool" >&2; exit 1; }
done

stop_process() {
  local pid=$1 dir=$2 pattern=$3 deadline
  lsof -a -p "$pid" -d cwd -Fn 2>/dev/null | grep -Fxq "n$dir" || return 0
  [[ $(ps -ww -p "$pid" -o args=) =~ $pattern ]] || return 0
  echo "正在停止 $4（PID $pid）"
  if ! kill -TERM "$pid" 2>/dev/null && kill -0 "$pid" 2>/dev/null; then
    echo "无法停止 $4，请检查进程权限。" >&2
    exit 1
  fi
  deadline=$((SECONDS + 30))
  while kill -0 "$pid" 2>/dev/null; do
    if (( SECONDS >= deadline )); then
      echo "$4 尚未退出，已保留数据库服务，请检查后重试。" >&2
      exit 1
    fi
    sleep 0.2
  done
}

# Give the launcher first chance to clean up its own process groups and gateway.
for pid in $(lsof -nP -t "$PWD/scripts/start-backend.sh" || true); do
  stop_process "$pid" "$PWD" '(^|/)bash (.+/)?start-backend[.]sh( --mini)?$' '项目启动脚本'
done

# A reused or orphaned service may have no launcher left.
stop_app() {
  local pid
  for pid in $(lsof -nP -t -iTCP:"$1" -sTCP:LISTEN || true); do
    stop_process "$pid" "$PWD/$2" "$3" "$2"
  done
}
vite='(^|/)node .*node_modules/([.]bin/vite|vite/bin/vite[.]js)( |$)'
stop_app 5173 web-admin "$vite"
stop_app 5174 web-exam "$vite"
stop_app 8088-8089 backend '(^|/)java .*com[.]examsystem[.]ExamSystemApplication( |$)'

# Include the temporary "compose run --rm" gateway. A project name alone can
# also match a different checkout with the same directory name.
stop_containers() {
  local ids id owner
  ids=$(docker compose --profile gateway ps --all --status running -q "$@")
  for id in $ids; do
    owner=$(docker inspect -f '{{index .Config.Labels "com.docker.compose.project.working_dir"}}' "$id")
    if [[ "$owner" != "$PWD" ]]; then
      echo "容器 $id 属于其他目录，已跳过。" >&2
      continue
    fi
    docker stop --timeout 30 "$id" >/dev/null
  done
}
stop_containers gateway
stop_containers postgres redis minio
echo '本项目本地服务已停止，数据库和文件数据已保留。'
