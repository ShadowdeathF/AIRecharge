# 变更文件清单

以 main 基线 `cc21649` 为起点，功能分支共变更 187 个文件。A 表示新增，M 表示修改。可用 `git diff --name-status cc21649..HEAD` 复核。

## 后端应用（98）

```text
A  apps/api/src/main/java/com/orionkey/config/AccountPasswordEncoder.java
M  apps/api/src/main/java/com/orionkey/config/DeviceRateLimitFilter.java
A  apps/api/src/main/java/com/orionkey/config/JobSchedulers.java
M  apps/api/src/main/java/com/orionkey/config/JwtAuthenticationFilter.java
M  apps/api/src/main/java/com/orionkey/config/SecurityConfig.java
M  apps/api/src/main/java/com/orionkey/config/WebMvcConfig.java
M  apps/api/src/main/java/com/orionkey/constant/CardKeyStatus.java
M  apps/api/src/main/java/com/orionkey/constant/OrderStatus.java
M  apps/api/src/main/java/com/orionkey/constant/OrderType.java
M  apps/api/src/main/java/com/orionkey/controller/AdminPaymentChannelController.java
A  apps/api/src/main/java/com/orionkey/controller/GuestReceiptController.java
M  apps/api/src/main/java/com/orionkey/controller/OrderController.java
M  apps/api/src/main/java/com/orionkey/controller/PaymentWebhookController.java
M  apps/api/src/main/java/com/orionkey/entity/CardKey.java
A  apps/api/src/main/java/com/orionkey/entity/EpayChannelRevision.java
M  apps/api/src/main/java/com/orionkey/entity/Order.java
M  apps/api/src/main/java/com/orionkey/entity/OrderItem.java
M  apps/api/src/main/java/com/orionkey/entity/PaymentChannel.java
M  apps/api/src/main/java/com/orionkey/entity/Product.java
M  apps/api/src/main/java/com/orionkey/entity/ProductSpec.java
M  apps/api/src/main/java/com/orionkey/finance/FinanceOrderSync.java
M  apps/api/src/main/java/com/orionkey/finance/FinanceTradeService.java
M  apps/api/src/main/java/com/orionkey/finance/repository/FinanceTradeRepository.java
A  apps/api/src/main/java/com/orionkey/invoice/AdminInvoiceController.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceApplication.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceController.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceDetails.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceEvent.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceFile.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceMailSender.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceProfile.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceRepository.java
A  apps/api/src/main/java/com/orionkey/invoice/InvoiceService.java
A  apps/api/src/main/java/com/orionkey/recharge/AiClubRechargeProvider.java
A  apps/api/src/main/java/com/orionkey/recharge/EligibilityChecks.java
A  apps/api/src/main/java/com/orionkey/recharge/FulfillmentCatalog.java
A  apps/api/src/main/java/com/orionkey/recharge/FulfillmentFields.java
A  apps/api/src/main/java/com/orionkey/recharge/MailNotice.java
A  apps/api/src/main/java/com/orionkey/recharge/MailNotices.java
A  apps/api/src/main/java/com/orionkey/recharge/MockRechargeProvider.java
A  apps/api/src/main/java/com/orionkey/recharge/MockRedemption.java
A  apps/api/src/main/java/com/orionkey/recharge/MockRedemptions.java
A  apps/api/src/main/java/com/orionkey/recharge/NotificationService.java
A  apps/api/src/main/java/com/orionkey/recharge/ProviderConfig.java
A  apps/api/src/main/java/com/orionkey/recharge/ProviderConfigs.java
A  apps/api/src/main/java/com/orionkey/recharge/ProviderResult.java
A  apps/api/src/main/java/com/orionkey/recharge/ProviderService.java
A  apps/api/src/main/java/com/orionkey/recharge/RechargeApi.java
A  apps/api/src/main/java/com/orionkey/recharge/RechargeDispatch.java
A  apps/api/src/main/java/com/orionkey/recharge/RechargeProvider.java
A  apps/api/src/main/java/com/orionkey/recharge/RechargeTask.java
A  apps/api/src/main/java/com/orionkey/recharge/RechargeTasks.java
A  apps/api/src/main/java/com/orionkey/recharge/RechargeWorkflow.java
A  apps/api/src/main/java/com/orionkey/recharge/TaskLog.java
A  apps/api/src/main/java/com/orionkey/recharge/TaskLogs.java
A  apps/api/src/main/java/com/orionkey/recharge/TokenCipher.java
M  apps/api/src/main/java/com/orionkey/repository/CardKeyRepository.java
M  apps/api/src/main/java/com/orionkey/repository/CartItemRepository.java
A  apps/api/src/main/java/com/orionkey/repository/EpayChannelRevisionRepository.java
M  apps/api/src/main/java/com/orionkey/repository/OrderRepository.java
M  apps/api/src/main/java/com/orionkey/repository/PaymentChannelRepository.java
M  apps/api/src/main/java/com/orionkey/repository/ProductRepository.java
M  apps/api/src/main/java/com/orionkey/repository/UserRepository.java
M  apps/api/src/main/java/com/orionkey/repository/WorkbenchQueryRepository.java
M  apps/api/src/main/java/com/orionkey/service/EmailService.java
M  apps/api/src/main/java/com/orionkey/service/EpayService.java
A  apps/api/src/main/java/com/orionkey/service/GuestReceiptService.java
M  apps/api/src/main/java/com/orionkey/service/MockPaymentService.java
A  apps/api/src/main/java/com/orionkey/service/OrderAccess.java
M  apps/api/src/main/java/com/orionkey/service/OrderService.java
M  apps/api/src/main/java/com/orionkey/service/PaymentService.java
M  apps/api/src/main/java/com/orionkey/service/impl/AdminCardKeyServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/AdminOrderServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/AdminPaymentChannelServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/AuthServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/CartServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/DashboardServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/DeliverServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/EmailServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/EpayServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/OrderServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/PaymentServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/ProductServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/UserServiceImpl.java
M  apps/api/src/main/java/com/orionkey/service/impl/WebhookServiceImpl.java
M  apps/api/src/main/java/com/orionkey/utils/JwtUtils.java
A  apps/api/src/main/java/com/orionkey/utils/PaymentLinks.java
A  apps/api/src/main/java/com/orionkey/wallet/AdminWalletController.java
A  apps/api/src/main/java/com/orionkey/wallet/PaidOrderService.java
A  apps/api/src/main/java/com/orionkey/wallet/UserWallet.java
A  apps/api/src/main/java/com/orionkey/wallet/WalletConfigService.java
A  apps/api/src/main/java/com/orionkey/wallet/WalletController.java
A  apps/api/src/main/java/com/orionkey/wallet/WalletFinanceService.java
A  apps/api/src/main/java/com/orionkey/wallet/WalletRechargeOrder.java
A  apps/api/src/main/java/com/orionkey/wallet/WalletRechargeService.java
A  apps/api/src/main/java/com/orionkey/wallet/WalletRepositories.java
A  apps/api/src/main/java/com/orionkey/wallet/WalletService.java
A  apps/api/src/main/java/com/orionkey/wallet/WalletTransaction.java
```

## 配置与数据库（7）

```text
M  apps/api/src/main/resources/application.yml
M  apps/api/src/main/resources/data.sql
A  apps/api/src/main/resources/db/migrations/20261207_01_payment_fees.sql
A  apps/api/src/main/resources/db/migrations/20261207_02_wallet.sql
A  apps/api/src/main/resources/db/migrations/20261207_03_invoices.sql
A  apps/api/src/main/resources/db/migrations/20261207_04_recharge.sql
A  apps/api/src/main/resources/db/migrations/20261207_05_epay_channel_history.sql
```

## 后端测试（21）

```text
A  apps/api/src/test/java/com/orionkey/AccountPasswordEncoderTests.java
A  apps/api/src/test/java/com/orionkey/EpayChannelHistoryTests.java
A  apps/api/src/test/java/com/orionkey/EpayConfirmationTests.java
A  apps/api/src/test/java/com/orionkey/EpayWalletIntegrationTests.java
M  apps/api/src/test/java/com/orionkey/MockPaymentDisabledTests.java
M  apps/api/src/test/java/com/orionkey/MockPaymentIntegrationTests.java
A  apps/api/src/test/java/com/orionkey/OrderReceiptAccessTests.java
M  apps/api/src/test/java/com/orionkey/RemovedFeaturesTests.java
A  apps/api/src/test/java/com/orionkey/TestCustomer.java
M  apps/api/src/test/java/com/orionkey/finance/CompanyCheckoutIntegrationTests.java
A  apps/api/src/test/java/com/orionkey/invoice/InvoiceIntegrationTests.java
A  apps/api/src/test/java/com/orionkey/invoice/InvoiceMailSenderTests.java
A  apps/api/src/test/java/com/orionkey/recharge/AiClubReadAdapterTests.java
A  apps/api/src/test/java/com/orionkey/recharge/GuestReceiptIntegrationTests.java
A  apps/api/src/test/java/com/orionkey/recharge/ProviderProtocolTests.java
A  apps/api/src/test/java/com/orionkey/recharge/RechargeWorkflowTests.java
A  apps/api/src/test/java/com/orionkey/recharge/TaskPaginationTests.java
A  apps/api/src/test/java/com/orionkey/wallet/GatewayCheckoutDurabilityTests.java
A  apps/api/src/test/java/com/orionkey/wallet/WalletIntegrationTests.java
A  apps/api/src/test/postgres/baseline-cc21649.sql
A  apps/api/src/test/postgres/verify-upgrade.cjs
```

## 前端页面和组件（36）

```text
M  apps/web/app/(store)/checkout/page.tsx
M  apps/web/app/(store)/home-content.tsx
M  apps/web/app/(store)/login/page.tsx
A  apps/web/app/(store)/my/account/page.tsx
A  apps/web/app/(store)/my/invoices/page.tsx
M  apps/web/app/(store)/my/orders/page.tsx
A  apps/web/app/(store)/my/recharge-tasks/page.tsx
A  apps/web/app/(store)/my/recharge/page.tsx
A  apps/web/app/(store)/my/transactions/page.tsx
M  apps/web/app/(store)/order/query/page.tsx
M  apps/web/app/(store)/pay/[orderId]/page.tsx
M  apps/web/app/(store)/product/[id]/product-actions.tsx
M  apps/web/app/(store)/profile/page.tsx
M  apps/web/app/(store)/register/page.tsx
A  apps/web/app/admin/invoices/page.tsx
M  apps/web/app/admin/orders/page.tsx
M  apps/web/app/admin/payment-channels/page.tsx
M  apps/web/app/admin/products/page.tsx
A  apps/web/app/admin/providers/page.tsx
A  apps/web/app/admin/recharge/page.tsx
M  apps/web/app/admin/users/page.tsx
A  apps/web/app/admin/wallet/page.tsx
A  apps/web/components/admin/fulfillment-fields.tsx
A  apps/web/components/admin/payment-callbacks.tsx
M  apps/web/components/layout/admin-sidebar.tsx
M  apps/web/components/layout/store-header.tsx
A  apps/web/components/shared/invoice-summary.tsx
M  apps/web/components/shared/order-status-badge.tsx
A  apps/web/components/store/account-data.tsx
A  apps/web/components/store/checkout-recovery.tsx
A  apps/web/components/store/guest-receipt-recovery.tsx
A  apps/web/components/store/invoice-fields.tsx
M  apps/web/components/store/product-card.tsx
A  apps/web/components/store/purchase-invoice.tsx
A  apps/web/components/store/recharge-task.tsx
A  apps/web/components/store/wallet-checkout.tsx
```

## 前端服务、类型和测试（15）

```text
A  apps/web/lib/checkout-attempt.ts
A  apps/web/lib/guest-receipt.ts
A  apps/web/lib/payment-link.ts
A  apps/web/lib/recharge-money.ts
M  apps/web/lib/tab-session.ts
A  apps/web/services/admin-wallet-api.ts
M  apps/web/services/api.ts
A  apps/web/services/invoice-api.ts
A  apps/web/tests/browser/README.md
A  apps/web/tests/browser/commerce-fixture.cjs
A  apps/web/tests/browser/commerce.cjs
A  apps/web/tests/guest-receipt.test.cjs
A  apps/web/tests/recharge-money.test.cjs
M  apps/web/tests/tab-session.test.cjs
M  apps/web/types/index.ts
```

## 仓库与文档（10）

```text
M  .env.example
M  .gitignore
M  README.md
A  docs/auto-recharge-files.md
A  docs/auto-recharge-upgrade.md
A  docs/auto-recharge-validation.md
A  docs/invoice-operations.md
A  docs/payment-channel-operations.md
A  docs/recharge-fulfillment.md
A  docs/wallet-finance.md
```
