// 服务端仍按手机号限流。倒计时按绝对时间计算，回到前台后不会多等。
function startCooldown(page) {
  clearInterval(page.smsTimer)
  const until = Date.now() + 60000
  const tick = () => {
    const wait = Math.max(0, Math.ceil((until - Date.now()) / 1000))
    page.setData({ wait })
    if (!wait) clearInterval(page.smsTimer)
  }
  tick()
  page.smsTimer = setInterval(tick, 1000)
}

module.exports = { startCooldown }
