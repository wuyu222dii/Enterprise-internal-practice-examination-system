import { test, expect, type Page } from '@playwright/test'

const password = process.env.E2E_ADMIN_PASSWORD ?? 'Admin@123'

async function login(page: Page) {
  await page.goto('/login')
  await page.getByPlaceholder('请输入员工号').fill('ADMIN001')
  await page.getByPlaceholder('请输入密码').fill(password)
  await page.getByRole('button', { name: '登录' }).click()
  await expect(page).toHaveURL(/change-password|departments/, { timeout: 15_000 })
}

// Both tests use the same disposable admin. Check login before changing the initial password.
test.skip(!process.env.E2E_WITH_BACKEND, 'Set E2E_WITH_BACKEND=1 and start an isolated backend')

test('login with backend redirects to departments', async ({ page }) => {
  await login(page)
})

test('admin login then import, wizard and monitor', async ({ page }) => {
  await login(page)
  if (page.url().includes('change-password')) {
    await page.getByLabel('当前密码').fill(password)
    await page.getByLabel('新密码', { exact: true }).fill('Admin@12345')
    await page.getByLabel('确认新密码').fill('Admin@12345')
    await page.getByRole('button', { name: '确认修改' }).click()
    await expect(page).toHaveURL(/departments/, { timeout: 15_000 })
  }

  await page.getByRole('link', { name: '题目导入' }).click()
  await expect(page.getByRole('heading', { name: /题目导入|导题/ })).toBeVisible()

  await page.getByRole('link', { name: '考试管理' }).click()
  await expect(page.getByRole('heading', { name: '考试管理' })).toBeVisible()
  await page.getByRole('link', { name: '创建考试' }).click()
  await expect(page).toHaveURL(/exams\/wizard/)
  await expect(page.getByLabel('停止新开卷时间')).toBeVisible()

  await page.getByRole('link', { name: '考试监控' }).click()
  await expect(page.getByRole('heading', { name: '考试监控' })).toBeVisible()
})
