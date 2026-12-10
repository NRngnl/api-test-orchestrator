Feature: billing serves an invoice prepared as a database fixture

Background:
* def billing = ato.apps().url('billing')
* ato.db('billing').execute('delete from invoices where order_id = 9001')

Scenario: an invoice inserted directly into the billing database is returned by the API
* ato.db('billing').insertSafe('invoices', { order_id: 9001, amount: 10, payment_status: 'approved', payment_ref: 'fixture-ref' })
Given url billing
And path 'invoices'
And param orderId = 9001
When method get
Then status 200
* match response == { id: '#number', orderId: 9001, amount: 10, paymentStatus: 'approved', paymentRef: 'fixture-ref' }
