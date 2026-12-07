import {expect, test} from '@playwright/test';

const id = n => `95190000-0000-4000-8000-${String(n).padStart(12, '0')}`;
const [org, team, mission, task, run, attempt, eventId, actor] = Array.from(
  {length: 8},
  (_, i) => id(i + 1),
);
const tracePath = `/workspace/${org}/trace`;
const runPath = `/workspace/${org}/teams/${team}/missions/${mission}/tasks/${task}/run`;
const runApi = `/api/v1/organizations/${org}/teams/${team}/missions/${mission}/tasks/${task}/execution-run`;
const traceApi = `/api/v1/organizations/${org}/trace-events`;
const reconciledAt = '2026-11-24T00:01:00Z';

async function openTaskEvent(page, role) {
  let runRequests = 0;
  const traceEvent = {
    id: eventId,
    eventType: 'TASK_CREATED',
    actorType: 'HUMAN',
    createdAt: reconciledAt,
    team: {id: team, name: 'Team'},
    mission: {id: mission, title: 'Mission'},
    task: {id: task, title: 'Task'},
  };
  const envelope = {
    organizationId: org,
    generatedAt: reconciledAt,
    runtimeStatus: 'UNAVAILABLE',
  };
  await page.route('**/api/v1/**', route => {
    const path = new URL(route.request().url()).pathname;
    switch (path) {
      case '/api/v1/auth/session':
        return route.fulfill({
          json: {
            data: {
              id: actor,
              displayName: 'Test operator',
              email: 'fixture@example.test',
            },
          },
        });
      case `/api/v1/auth/workspaces/${org}`:
        return route.fulfill({
          json: {data: {id: org, name: 'Workspace', role}},
        });
      case traceApi:
        return route.fulfill({
          json: {
            data: {
              ...envelope,
              items: [traceEvent],
              page: 0,
              size: 20,
              total: 1,
            },
          },
        });
      case `${traceApi}/${eventId}`:
        return route.fulfill({json: {data: {...envelope, event: traceEvent}}});
      case runApi:
        runRequests++;
        return route.fulfill({
          json: {
            data: {
              id: run,
              teamId: team,
              missionId: mission,
              taskId: task,
              status: 'IN_REVIEW',
              revision: '1',
              waitReason: null,
              attempts: [
                {id: attempt, number: 1, status: 'SUCCEEDED', reconciledAt},
              ],
              accounting: {
                settledMicrousd: '12345',
                heldMicrousd: '0',
                unknownMicrousd: '0',
                unresolvedReservations: '0',
                inputTokens: '10',
                outputTokens: '3',
              },
            },
          },
        });
      default:
        return route.fulfill({status: 404});
    }
  });
  await page.goto(tracePath);
  await page.getByTestId('trace-event').click();
  await expect(page.getByTestId('trace-selected')).toBeVisible();
  return () => runRequests;
}

test('admin reaches exact Task Run, cost and reconciled Attempt from Trace', async ({
  page,
}) => {
  const requests = await openTaskEvent(page, 'ADMIN');
  await expect(page.getByText(/Để xem token và chi phí đã ghi nhận/)).toBeVisible();
  const link = page.getByRole('link', {name: 'Xem Run và chi phí của Task'});
  await expect(link).toHaveAttribute('href', runPath);
  await link.click();
  await expect(page).toHaveURL(runPath);
  await expect(
    page.getByText('Đã đối soát: 0.012345 USD', {exact: true}),
  ).toBeVisible();
  await expect(page.locator(`#attempt-${attempt}`)).toContainText(
    `Đã đối soát lúc ${reconciledAt}`,
  );
  expect(requests()).toBeGreaterThan(0);
});

test('member Trace shows Task link without requesting privileged Run data', async ({
  page,
}) => {
  const requests = await openTaskEvent(page, 'MEMBER');
  await expect(page.getByText(/Để xem token và chi phí đã ghi nhận/)).toHaveCount(0);
  await expect(
    page.getByRole('link', {name: 'Mở task', exact: true}),
  ).toBeVisible();
  await expect(
    page.getByRole('link', {name: 'Xem Run và chi phí của Task'}),
  ).toHaveCount(0);
  expect(requests()).toBe(0);
});
