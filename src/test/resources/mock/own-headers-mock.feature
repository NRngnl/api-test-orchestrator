Feature: mock with its own response headers

Background:
* configure responseHeaders = { 'X-Own': 'kept' }

Scenario: pathMatches('/health')
* def response = { ok: true }

Scenario: pathMatches('/scoped')
* def responseHeaders = { 'X-Scoped': 'kept' }
* def response = { ok: true }
