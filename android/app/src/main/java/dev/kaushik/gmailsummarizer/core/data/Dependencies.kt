package dev.kaushik.gmailsummarizer.core.data

import android.content.Context
import androidx.room.Room
import dagger.Binds
import dagger.Module
import dagger.Provides
import dagger.hilt.InstallIn
import dagger.hilt.android.qualifiers.ApplicationContext
import dagger.hilt.components.SingletonComponent
import dev.kaushik.gmailsummarizer.background.Scheduler
import dev.kaushik.gmailsummarizer.core.domain.*
import dev.kaushik.gmailsummarizer.core.llm.MessagesGateway
import dev.kaushik.gmailsummarizer.core.mail.GmailTransport
import javax.inject.Singleton

@Module @InstallIn(SingletonComponent::class) abstract class PortsModule {
    @Binds abstract fun mail(value: GmailTransport): MailSource
    @Binds abstract fun delivery(value: GmailTransport): DigestDelivery
    @Binds abstract fun llm(value: MessagesGateway): LlmGateway
    @Binds abstract fun scheduler(value: Scheduler): DigestScheduler
}
@Module @InstallIn(SingletonComponent::class) object StorageModule {
    @Provides @Singleton fun database(@ApplicationContext context: Context): AppDatabase = Room.databaseBuilder(context, AppDatabase::class.java, "summarizer.db").build()
}
