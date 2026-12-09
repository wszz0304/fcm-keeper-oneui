#!/system/bin/sh
# 启动守护进程（通常由「FCM 监控」App 调用；手动：su -M -c sh /data/adb/fcm-keeper/start.sh）
# 二进制由 App 释放到数据目录，本脚本不负责更新。
# 第一个参数是数据目录，缺省 /data/adb/fcm-keeper（root）；Shizuku 模式传 /data/local/tmp/fcm-keeper。
# root 下用 -M 让守护进程跑在全局挂载命名空间（hosts bind mount 才能对所有 App 生效）。
D=${1:-/data/adb/fcm-keeper}
BIN=$D/fcm-keeper-run
mkdir -p "$D" || exit 1
[ -x "$BIN" ] || { echo "找不到 $BIN"; exit 1; }
if [ -f "$D/supervisor.pid" ] && kill -0 "$(cat "$D/supervisor.pid")" 2>/dev/null; then
  echo "已在运行 supervisor=$(cat "$D/supervisor.pid")"; exit 0
fi
export D
export FCM_KEEPER_DIR="$D"
setsid sh -c 'echo $$ > "$D/supervisor.pid"
  while true; do
    echo "$(date +%F_%T) supervisor start" >> "$D/daemon.out"
    "$D/fcm-keeper-run" daemon >> "$D/daemon.out" 2>&1
    sleep 10
  done' </dev/null >/dev/null 2>&1 &
sleep 2
echo "已启动 supervisor=$(cat "$D/supervisor.pid" 2>/dev/null) daemon=$(head -1 "$D/lock" 2>/dev/null)"
