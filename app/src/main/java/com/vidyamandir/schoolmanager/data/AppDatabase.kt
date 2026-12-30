package com.vidyamandir.schoolmanager.data

import android.content.Context
import androidx.room.Database
import androidx.room.Room
import androidx.room.RoomDatabase
import androidx.room.migration.Migration
import androidx.sqlite.db.SupportSQLiteDatabase
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch

@Database(
    entities = [
        SchoolClass::class,
        Teacher::class,
        Student::class,
        ExamDefinition::class,
        ExamSubject::class,
        ExamResult::class,
        StudentExamSummary::class,
        ExamSubjectComponent::class,
        ExamResultComponent::class,
        FeePayment::class,
        LateFeeRule::class
    ],
    version = 13,
    exportSchema = false
)
abstract class AppDatabase : RoomDatabase() {

    abstract fun schoolDao(): SchoolDao

    companion object {
        const val CURRENT_DB_VERSION = 13


        private val MIGRATION_4_5 = object : Migration(4, 5) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE classes ADD COLUMN subjects TEXT NOT NULL DEFAULT ''"
                )
            }
        }

        private val MIGRATION_5_6 = object : Migration(5, 6) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `exam_subject_components` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `examSubjectId` INTEGER NOT NULL,
                    `componentName` TEXT NOT NULL,
                    `maxMarks` INTEGER NOT NULL,
                    `position` INTEGER NOT NULL,
                    FOREIGN KEY(`examSubjectId`) REFERENCES `exam_subjects`(`id`)
                    ON UPDATE NO ACTION ON DELETE CASCADE)"""
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_exam_subject_components_examSubjectId` ON `exam_subject_components` (`examSubjectId`)"
                )
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `exam_result_components` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `examResultId` INTEGER NOT NULL,
                    `componentName` TEXT NOT NULL,
                    `maxMarks` INTEGER NOT NULL,
                    `obtainedMarks` INTEGER NOT NULL,
                    `position` INTEGER NOT NULL,
                    FOREIGN KEY(`examResultId`) REFERENCES `exam_results`(`id`)
                    ON UPDATE NO ACTION ON DELETE CASCADE)"""
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_exam_result_components_examResultId` ON `exam_result_components` (`examResultId`)"
                )
            }
        }

        private val MIGRATION_6_7 = object : Migration(6, 7) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `fee_payments_new` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `studentId` INTEGER NOT NULL,
                    `studentName` TEXT NOT NULL DEFAULT '',
                    `receiptNo` TEXT NOT NULL DEFAULT '',
                    `academicYear` INTEGER NOT NULL DEFAULT 2026,
                    `paidMonths` TEXT NOT NULL DEFAULT '',
                    `baseAmount` REAL NOT NULL DEFAULT 0.0,
                    `lateFeeAmount` REAL NOT NULL DEFAULT 0.0,
                    `totalAmount` REAL NOT NULL DEFAULT 0.0,
                    `paymentDate` INTEGER NOT NULL DEFAULT 0,
                    `waivedFineAmount` REAL NOT NULL DEFAULT 0.0)"""
                )
                database.execSQL(
                    """INSERT INTO `fee_payments_new` (id, studentId, studentName, receiptNo, academicYear, paidMonths, baseAmount, lateFeeAmount, totalAmount, paymentDate, waivedFineAmount)
                    SELECT id, studentId, studentName, receiptNo, academicYear, paidMonths, baseAmount, lateFeeAmount, totalAmount, paymentDate, 0.0
                    FROM `fee_payments`"""
                )
                database.execSQL("DROP TABLE `fee_payments`")
                database.execSQL("ALTER TABLE `fee_payments_new` RENAME TO `fee_payments`")
                database.execSQL("CREATE INDEX IF NOT EXISTS `index_fee_payments_studentId` ON `fee_payments` (`studentId`)")
            }
        }

        private val MIGRATION_7_8 = object : Migration(7, 8) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE students ADD COLUMN admissionYear INTEGER NOT NULL DEFAULT 2026"
                )
            }
        }

        private val MIGRATION_8_9 = object : Migration(8, 9) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN passMarks INTEGER NOT NULL DEFAULT 40")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN hasTerm1 INTEGER NOT NULL DEFAULT 1")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN maxTerm1 INTEGER NOT NULL DEFAULT 20")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN hasTerm2 INTEGER NOT NULL DEFAULT 1")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN maxTerm2 INTEGER NOT NULL DEFAULT 30")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN hasTerm3Written INTEGER NOT NULL DEFAULT 1")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN maxTerm3Written INTEGER NOT NULL DEFAULT 40")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN hasTerm3Oral INTEGER NOT NULL DEFAULT 1")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN maxTerm3Oral INTEGER NOT NULL DEFAULT 10")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN term3WrittenLabel TEXT NOT NULL DEFAULT 'Written'")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN term3OralLabel TEXT NOT NULL DEFAULT 'Oral/Practical'")

                database.execSQL("ALTER TABLE exam_results ADD COLUMN passMarks INTEGER NOT NULL DEFAULT 40")
                database.execSQL("ALTER TABLE exam_results ADD COLUMN term1Marks INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE exam_results ADD COLUMN term2Marks INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE exam_results ADD COLUMN term3WrittenMarks INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE exam_results ADD COLUMN term3OralMarks INTEGER NOT NULL DEFAULT 0")

                database.execSQL(
                    """CREATE TABLE IF NOT EXISTS `student_exam_summaries` (
                    `id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL,
                    `studentId` INTEGER NOT NULL,
                    `examName` TEXT NOT NULL,
                    `academicYear` INTEGER NOT NULL,
                    `progress` TEXT NOT NULL,
                    `attendance` TEXT NOT NULL,
                    `character` TEXT NOT NULL,
                    `positionInClass` TEXT NOT NULL,
                    `remarks` TEXT NOT NULL,
                    FOREIGN KEY(`studentId`) REFERENCES `students`(`id`)
                    ON UPDATE NO ACTION ON DELETE CASCADE)"""
                )
                database.execSQL(
                    "CREATE INDEX IF NOT EXISTS `index_student_exam_summaries_studentId` ON `student_exam_summaries` (`studentId`)"
                )
            }
        }

        private val MIGRATION_9_10 = object : Migration(9, 10) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL(
                    "ALTER TABLE teachers ADD COLUMN permissions TEXT NOT NULL DEFAULT 'PUBLISH_RESULT'"
                )
            }
        }

        private val MIGRATION_10_11 = object : Migration(10, 11) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE fee_payments ADD COLUMN settledMonths TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE fee_payments ADD COLUMN fineDetails TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE fee_payments ADD COLUMN collectedBy TEXT NOT NULL DEFAULT 'Admin'")
                database.execSQL("ALTER TABLE fee_payments ADD COLUMN isCancelled INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE fee_payments ADD COLUMN cancelReason TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE fee_payments ADD COLUMN cancelledAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_11_12 = object : Migration(11, 12) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE classes ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE teachers ADD COLUMN authUid TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE teachers ADD COLUMN authEmail TEXT NOT NULL DEFAULT ''")
                database.execSQL("ALTER TABLE teachers ADD COLUMN authRevision INTEGER NOT NULL DEFAULT 1")
                database.execSQL("ALTER TABLE teachers ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE students ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE exams ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE exam_subjects ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE exam_results ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE student_exam_summaries ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE fee_payments ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
                database.execSQL("ALTER TABLE late_fee_rules ADD COLUMN updatedAt INTEGER NOT NULL DEFAULT 0")
            }
        }

        private val MIGRATION_12_13 = object : Migration(12, 13) {
            override fun migrate(database: SupportSQLiteDatabase) {
                database.execSQL("ALTER TABLE students ADD COLUMN feeHistory TEXT NOT NULL DEFAULT ''")
            }
        }

        @Volatile
        private var INSTANCE: AppDatabase? = null

        fun getDatabase(context: Context, scope: CoroutineScope): AppDatabase {
            return INSTANCE ?: synchronized(this) {
                val instance = Room.databaseBuilder(
                    context.applicationContext,
                    AppDatabase::class.java,
                    "vivekananda_vidyamandir.db"
                )
                    .addMigrations(
                        MIGRATION_4_5,
                        MIGRATION_5_6,
                        MIGRATION_6_7,
                        MIGRATION_7_8,
                        MIGRATION_8_9,
                        MIGRATION_9_10,
                        MIGRATION_10_11,
                        MIGRATION_11_12,
                        MIGRATION_12_13
                    )
                    .fallbackToDestructiveMigrationOnDowngrade()
                    .addCallback(DatabaseCallback(scope))
                    .build()
                INSTANCE = instance
                instance
            }
        }

        fun closeDatabase() {
            synchronized(this) {
                INSTANCE?.close()
                INSTANCE = null
            }
        }

        private class DatabaseCallback(
            private val scope: CoroutineScope
        ) : RoomDatabase.Callback() {
            override fun onCreate(db: SupportSQLiteDatabase) {
                super.onCreate(db)
                INSTANCE?.let { database ->
                    scope.launch(Dispatchers.IO) {
                        val dao = database.schoolDao()
                        dao.insertLateFeeRule(LateFeeRule(dayFrom = 1, dayTo = 4, fineAmount = 0.0))
                        dao.insertLateFeeRule(LateFeeRule(dayFrom = 5, dayTo = 9, fineAmount = 20.0))
                        dao.insertLateFeeRule(LateFeeRule(dayFrom = 10, dayTo = 19, fineAmount = 40.0))
                        dao.insertLateFeeRule(LateFeeRule(dayFrom = 20, dayTo = 29, fineAmount = 60.0))
                        dao.insertLateFeeRule(LateFeeRule(dayFrom = 30, dayTo = 9999, fineAmount = 100.0))
                    }
                }
            }
        }
    }
}
