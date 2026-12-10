Feature: payment provider

Scenario: pathMatches('/charges') && methodIs('post')
* def declined = request.amount > 1000
* def response = { id: '#("charge-" + request.orderId)', status: '#(declined ? "declined" : "approved")' }
