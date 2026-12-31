import { test, expect } from '@playwright/test'

test('login page shows admin form', async ({ page }) => {
  await page.goto('/login')
  await expect(page.getByRole('heading', { name: '管理后台' })).toBeVisible()
  await expect(page.getByPlaceholder('请输入员工号')).toBeVisible()
  await expect(page.getByRole('button', { name: '登录' })).toBeVisible()
})
