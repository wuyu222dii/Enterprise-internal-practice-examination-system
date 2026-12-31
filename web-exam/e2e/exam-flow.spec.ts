import { test, expect } from '@playwright/test'

test('exam open save submit and result', async ({ page }) => {
  test.skip(!process.env.E2E_WITH_BACKEND, 'Set E2E_WITH_BACKEND=1 and start backend on :8088')

  await page.goto('/login')
  await page.getByPlaceholder('请输入员工号').fill('EXAM001')
  await page.getByPlaceholder('请输入密码', { exact: true }).fill('Admin@123')
  await page.getByRole('button', { name: '登录' }).click()
  await expect(page).toHaveURL(/tasks/, { timeout: 15_000 })

  await page.getByRole('listitem').filter({ hasText: 'EX-DEMO1' }).getByRole('link', { name: /查看详情|继续考试/ }).click()
  await expect(page).toHaveURL(/\/exams\//)

  const start = page.getByRole('button', { name: /开始考试|继续考试/ })
  await expect(start).toBeVisible()
  const resume = (await start.innerText()) === '继续考试'
  await start.click()
  if (!resume) await page.getByRole('button', { name: '确认开卷', exact: true }).click()
  await expect(page).toHaveURL(/\/attempts\//, { timeout: 15_000 })

  const questions = page.getByRole('complementary', { name: '答题卡' }).getByRole('button')
  await expect(questions.first()).toBeVisible()
  const count = await questions.count()
  for (let i = 0; i < count; i++) {
    await questions.nth(i).click()
    await page.locator('.option-label').first().click()
    await expect(page.getByText('本题已保存')).toBeVisible()
  }
  await page.getByRole('button', { name: '交卷', exact: true }).click()
  await expect(page.getByRole('dialog')).toContainText(`已答 ${count} 题，未答 0 题`)
  await page.getByRole('button', { name: '确认交卷', exact: true }).click()
  await expect(page).toHaveURL(/\/result/, { timeout: 15_000 })
  await expect(page.locator('.result-card')).toBeVisible()
  await expect(page.locator('.review-section')).toHaveCount(0)
})
