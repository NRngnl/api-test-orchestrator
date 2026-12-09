Feature: the payment provider mock decides the payment status

Background:
* def orders = ato.apps().url('orders')
* ato.mocks().start({ feature: 'classpath:payment-provider.feature', port: 9090 })
* configure afterScenario = function() { ato.mocks().stopAll() }

Scenario: an order above the provider limit is declined
Given url orders
And path 'orders'
And param item = 'monitor'
And param amount = 5000
When method post
Then status 201
* match response == { id: '#number', status: 'PAYMENT_DECLINED' }
* def invoiceRows = ato.db('billing').query('select payment_status, payment_ref from invoices where order_id = ?', [response.id])
* match invoiceRows == [{ payment_status: 'declined', payment_ref: '#("charge-" + response.id)' }]
