Feature: mock that sets its own connection header

Background:
* configure responseHeaders = { 'connection': 'keep-alive' }

Scenario: pathMatches('/health')
* def response = { ok: true }
