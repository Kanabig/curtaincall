import { expect, test } from '@playwright/test'

test('루트가 연습 입구다', async ({ page }) => {
  await page.goto('/')
  await expect(page.getByLabel('닉네임')).toBeVisible()
  await expect(page.getByRole('button', { name: '연습 참가하기' })).toBeVisible()
})

test('옛 경로는 404 안내가 나온다', async ({ page }) => {
  for (const path of ['/performances', '/login', '/admin']) {
    await page.goto(path)
    await expect(page.getByText('페이지를 찾을 수 없어요')).toBeVisible()
  }
})
