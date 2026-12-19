package kafka.console

import com.xuxd.kafka.console.beans.{MessageFilter, MessageSearchLimits, MessageSearchResult}
import com.xuxd.kafka.console.config.{ContextConfigHolder, KafkaConfig}
import com.xuxd.kafka.console.utils.KafkaAdminResults
import org.apache.kafka.clients.admin.{Admin, DeleteRecordsOptions, DescribeTopicsOptions, ListOffsetsOptions, OffsetSpec, RecordsToDelete}
import org.apache.kafka.clients.consumer.{ConsumerConfig, ConsumerRecord, KafkaConsumer}
import org.apache.kafka.clients.producer.{ProducerRecord, RecordMetadata}
import org.apache.kafka.common.{IsolationLevel, TopicPartition}
import org.apache.kafka.common.errors.{InterruptException, LeaderNotAvailableException, NotLeaderOrFollowerException, TimeoutException => KafkaTimeoutException, UnknownTopicOrPartitionException}
import org.apache.kafka.common.header.internals.RecordHeader
import org.apache.kafka.common.requests.ListOffsetsResponse

import java.nio.charset.StandardCharsets
import java.time.Duration
import java.util
import java.util.concurrent.{CompletionException, ExecutionException, Future, TimeUnit, TimeoutException => JavaTimeoutException}
import java.util.{Collections, Properties}
import scala.collection.mutable
import scala.collection.mutable.ArrayBuffer
import scala.jdk.CollectionConverters.{CollectionHasAsScala, MapHasAsJava, SeqHasAsJava}

/**
 * kafka-console-ui.
 *
 * @author xuxd
 * @date 2021-12-11 09:39:40
 * */
class MessageConsole(config: KafkaConfig) extends KafkaConsole(config: KafkaConfig) with Logging {

    private val DEFAULT_FETCH_MAX_BYTES = 10 * 1024 * 1024

    def searchBy(partitions: util.Collection[TopicPartition], startTime: Long, endTime: Long,
        limits: MessageSearchLimits, filter: MessageFilter): MessageSearchResult = {
        search(partitions, startTime, endTime, 0, limits, filter)
    }

    def searchLatest(partitions: util.Collection[TopicPartition], count: Int,
        limits: MessageSearchLimits, filter: MessageFilter): MessageSearchResult = {
        require(count > 0 && count <= MessageSearchLimits.MAX_LATEST_COUNT)
        search(partitions, 0L, Long.MaxValue, count, limits, filter)
    }

    private def search(partitions: util.Collection[TopicPartition], startTime: Long, endTime: Long,
        count: Int, limits: MessageSearchLimits, filter: MessageFilter): MessageSearchResult = {
        val result = new MessageSearchResult()
        if (partitions == null || partitions.isEmpty) {
            return result
        }

        val deadline = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(limits.timeoutMs())
        val windows = mutable.LinkedHashMap.empty[TopicPartition, PartitionWindow]
        val failures = mutable.LinkedHashMap.empty[TopicPartition, String]
        withAdminClientAndCatchError(admin => {
            val requested = partitions.asScala.toSeq
            val ordered = if (requested.size == 1 && requested.head.partition() == -1) {
                val topic = requested.head.topic()
                val options = new DescribeTopicsOptions().timeoutMs(remainingMillis(deadline).toInt)
                val description = admin.describeTopics(Collections.singleton(topic), options)
                    .topicNameValues().get(topic).get(remainingNanos(deadline), TimeUnit.NANOSECONDS)
                description.partitions().asScala.map(p => new TopicPartition(topic, p.partition())).toSeq.sortBy(_.partition())
            } else {
                requested.distinct.sortBy(tp => (tp.topic(), tp.partition()))
            }
            // 最近 N 条先固定末端。后续追加、补查时重新读到的较新消息均不进入窗口。
            val (starts, ends) = if (count > 0) {
                val high = resolveOffsets(admin, ordered, OffsetSpec.latest(), deadline, failures)
                val low = resolveOffsets(admin, ordered.filter(high.contains), OffsetSpec.earliest(), deadline, failures)
                (low, high)
            } else {
                val low = resolveOffsets(admin, ordered, OffsetSpec.forTimestamp(startTime), deadline, failures)
                val high = resolveOffsets(admin, ordered.filter(low.contains), OffsetSpec.forTimestamp(endTime), deadline, failures)
                (low, high)
            }
            ordered.foreach { tp =>
                if (starts.contains(tp) && ends.contains(tp)) {
                    windows.put(tp, new PartitionWindow(starts(tp), ends(tp), count))
                }
            }
        }, e => {
            if (isInterrupt(e)) {
                Thread.currentThread().interrupt()
            }
            result.setFailed(true)
            result.setErrorMessage(sanitizeError(e))
        })

        if (result.isFailed) {
            return result
        }
        failures.foreach { case (tp, reason) =>
            result.getFailedPartitions.add(new MessageSearchResult.FailedPartition(tp.partition(), reason))
        }
        if (windows.isEmpty) {
            result.setFailed(true)
            result.setErrorMessage(failures.values.headOption.getOrElse("查询分区位点失败"))
            return result
        }
        if (failures.nonEmpty) {
            result.addTruncationReason(MessageSearchResult.REASON_PARTIAL_PARTITION_FAILURE)
        }

        val pending = mutable.LinkedHashMap.from(windows.filterNot(_._2.complete))
        if (pending.nonEmpty && remainingNanos(deadline) <= 0) {
            result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
        } else if (pending.nonEmpty) {
            val props = new Properties()
            props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
            props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, String.valueOf(Math.min(500, limits.scanLimit())))
            props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, String.valueOf(Math.max(1000L, remainingMillis(deadline))))
            if (count > 0) {
                props.put(ConsumerConfig.AUTO_OFFSET_RESET_CONFIG, "none")
            }
            val context = ContextConfigHolder.CONTEXT_CONFIG.get()
            if (context == null || !context.getProperties.containsKey(ConsumerConfig.FETCH_MAX_BYTES_CONFIG)) {
                props.put(ConsumerConfig.FETCH_MAX_BYTES_CONFIG, String.valueOf(DEFAULT_FETCH_MAX_BYTES))
            }
            withConsumerAndCatchError(
                consumer => pollWindows(consumer, pending, endTime, deadline, limits, filter, result),
                e => {
                    if (isInterrupt(e)) {
                        Thread.currentThread().interrupt()
                    }
                    result.setErrorMessage(sanitizeError(e))
                    if (result.getSearchNum == 0 && failures.isEmpty) {
                        result.setFailed(true)
                    } else if (e.isInstanceOf[KafkaTimeoutException] || e.isInstanceOf[JavaTimeoutException]) {
                        result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
                    } else {
                        result.addTruncationReason(MessageSearchResult.REASON_POLL_ERROR)
                    }
                }, props)
        }

        if (count > 0) {
            windows.foreach { case (tp, window) =>
                result.getWindows.add(new MessageSearchResult.PartitionWindow(tp.partition(), window.visible, window.status))
            }
            result.sortLatest()
        }
        result
    }

    // 每段宽度不超过还缺的可见消息数。即使一段没有空洞，也不会过滤或保存窗口以前的消息。
    private final class PartitionWindow(beginning: Long, end: Long, count: Int) {
        private val floor = Math.max(beginning, end - MessageSearchLimits.MAX_LOOKBACK_OFFSETS)
        private var segments = 1
        var upper: Long = end
        var lower: Long = if (count == 0) beginning else Math.max(beginning, end - count)
        var visible: Int = 0
        var status: String = if (lower >= upper) "EXHAUSTED" else "INCOMPLETE"

        def complete: Boolean = status != "INCOMPLETE"

        def finishSegment(result: MessageSearchResult): Unit = {
            if (count == 0 || visible >= count) {
                status = "FILLED"
            } else if (lower == beginning) {
                status = "EXHAUSTED"
            } else if (lower <= floor || segments >= MessageSearchLimits.MAX_LOOKBACK_SEGMENTS) {
                status = "LOOKBACK_LIMIT"
                result.addTruncationReason(MessageSearchResult.REASON_LOOKBACK_LIMIT)
            } else {
                upper = lower
                lower = Math.max(floor, upper - (count - visible))
                segments += 1
            }
        }
    }

    private def pollWindows(consumer: KafkaConsumer[Array[Byte], Array[Byte]],
        pending: mutable.LinkedHashMap[TopicPartition, PartitionWindow], endTime: Long, deadline: Long,
        limits: MessageSearchLimits, filter: MessageFilter, result: MessageSearchResult): Unit = {
        consumer.assign(pending.keys.toList.asJava)
        pending.foreach { case (tp, window) => consumer.seek(tp, window.lower) }
        var emptyPolls = 0

        def stop(): Boolean = {
            if (Thread.currentThread().isInterrupted) {
                throw new InterruptException("Message search interrupted")
            }
            if (remainingNanos(deadline) <= 0L) {
                result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
                return true
            }
            result.reachedLimit(limits)
        }

        while (pending.nonEmpty && !stop()) {
            val batch = consumer.poll(remainingDuration(deadline))
            if (batch.isEmpty && batch.nextOffsets().isEmpty) {
                emptyPolls += 1
                if (emptyPolls >= 2) {
                    result.addTruncationReason(MessageSearchResult.REASON_TIMEOUT)
                    return
                }
            } else {
                emptyPolls = 0
            }

            val partitions = pending.keys.toList.iterator
            while (partitions.hasNext) {
                val tp = partitions.next()
                val window = pending(tp)
                val rows = batch.records(tp).iterator()
                var done = false
                while (!done && rows.hasNext) {
                    val row = rows.next()
                    if (row.offset() >= window.upper) {
                        done = true
                    } else if (row.offset() >= window.lower) {
                        if (stop()) {
                            return
                        }
                        window.visible += 1
                        if (!result.scan(row, endTime, filter, limits)) {
                            return
                        }
                        done = row.offset() == window.upper - 1
                    }
                }
                // 事务控制记录或被过滤的事务可以只推进位点，不返回用户记录。
                if (done || Option(batch.nextOffsets().get(tp)).exists(_.offset() >= window.upper)) {
                    window.finishSegment(result)
                    if (window.complete) {
                        pending.remove(tp)
                        consumer.pause(Collections.singleton(tp))
                    } else if (!stop()) {
                        consumer.seek(tp, window.lower)
                    } else {
                        return
                    }
                }
            }
        }
    }

    def searchBy(
        tp2o: util.Map[TopicPartition, Long]): util.Map[TopicPartition, ConsumerRecord[Array[Byte], Array[Byte]]] = {
        val res = new util.HashMap[TopicPartition, ConsumerRecord[Array[Byte], Array[Byte]]]()
        if (tp2o == null || tp2o.isEmpty) {
            return res
        }

        val timeoutMs = MessageSearchLimits.effectiveTimeoutMs(
            ContextConfigHolder.CONTEXT_CONFIG.get().getRequestTimeoutMs())
        val deadlineNanos = System.nanoTime() + TimeUnit.MILLISECONDS.toNanos(timeoutMs)

        val props = new Properties()
        props.put(ConsumerConfig.ENABLE_AUTO_COMMIT_CONFIG, "false")
        props.put(ConsumerConfig.MAX_POLL_RECORDS_CONFIG, String.valueOf(Math.min(500, Math.max(1, tp2o.size()))))
        props.put(ConsumerConfig.DEFAULT_API_TIMEOUT_MS_CONFIG, String.valueOf(Math.max(1000L, timeoutMs)))

        withConsumerAndCatchError(consumer => {
            val pending = new util.HashSet[TopicPartition](tp2o.keySet())
            val endOffsets = consumer.endOffsets(pending, remainingDuration(deadlineNanos))
            val beginOffsets = consumer.beginningOffsets(pending, remainingDuration(deadlineNanos))
            pending.removeIf { tp =>
                val begin = beginOffsets.get(tp)
                val end = endOffsets.get(tp)
                begin == null || end == null || tp2o.get(tp) < begin || tp2o.get(tp) >= end
            }
            if (!pending.isEmpty) {
                consumer.assign(pending)
                pending.asScala.foreach(tp => consumer.seek(tp, tp2o.get(tp)))

                var remaining = remainingNanos(deadlineNanos)
                while (!pending.isEmpty && remaining > 0L) {
                    if (Thread.currentThread().isInterrupted) {
                        throw new InterruptException("Message offset search interrupted")
                    }
                    val records = consumer.poll(Duration.ofNanos(remaining))
                    val completed = new util.ArrayList[TopicPartition]()
                    pending.removeIf { tp =>
                        val batch = records.records(tp)
                        val requested = tp2o.get(tp)
                        if (!batch.isEmpty && batch.get(0).offset() == requested) {
                            res.put(tp, batch.get(0))
                        }
                        // Transaction markers advance the position without returning a user record.
                        val done = !batch.isEmpty || Option(records.nextOffsets().get(tp)).exists(_.offset() > requested)
                        if (done) {
                            completed.add(tp)
                        }
                        done
                    }
                    if (!completed.isEmpty && !pending.isEmpty) {
                        consumer.pause(completed)
                    }
                    remaining = remainingNanos(deadlineNanos)
                }
            }
        }, e => {
            log.error("searchBy offset failed: {}", e.getClass.getSimpleName)
            if (isInterrupt(e)) {
                Thread.currentThread().interrupt()
            }
            throw e
        }, props)
        res
    }

    private def resolveOffsets(admin: Admin, partitions: Seq[TopicPartition], spec: OffsetSpec,
        deadline: Long, failed: mutable.Map[TopicPartition, String]): mutable.Map[TopicPartition, Long] = {
        val resolved = mutable.LinkedHashMap.empty[TopicPartition, Long]
        if (partitions.isEmpty) {
            return resolved
        }
        val leftMs = remainingMillis(deadline)
        if (leftMs <= 0L) {
            partitions.foreach(tp => failed.put(tp, "Kafka 请求超时"))
            return resolved
        }

        val readCommitted = Option(ContextConfigHolder.CONTEXT_CONFIG.get())
            .exists(ctx => "read_committed".equalsIgnoreCase(ctx.getProperties.getProperty(ConsumerConfig.ISOLATION_LEVEL_CONFIG)))
        val isolation = if (readCommitted) IsolationLevel.READ_COMMITTED else IsolationLevel.READ_UNCOMMITTED
        val specs = partitions.map(_ -> spec).toMap.asJava
        val listResult = admin.listOffsets(specs, new ListOffsetsOptions(isolation).timeoutMs(leftMs.toInt))
        val needLatest = ArrayBuffer.empty[TopicPartition]
        partitions.foreach { tp =>
            try {
                val info = listResult.partitionResult(tp).get(Math.max(0L, remainingNanos(deadline)), TimeUnit.NANOSECONDS)
                if (info != null && info.offset() != ListOffsetsResponse.UNKNOWN_OFFSET) {
                    resolved.put(tp, info.offset())
                } else if (info != null && spec.isInstanceOf[OffsetSpec.TimestampSpec]) {
                    needLatest += tp
                } else {
                    failed.put(tp, "未能获取分区位点")
                }
            } catch {
                case ex: Exception =>
                    if (isInterrupt(ex)) {
                        Thread.currentThread().interrupt()
                    }
                    failed.put(tp, sanitizeError(ex))
            }
        }
        if (needLatest.nonEmpty) {
            resolved ++= resolveOffsets(admin, needLatest.toSeq, OffsetSpec.latest(), deadline, failed)
        }
        resolved
    }

    private def remainingNanos(deadlineNanos: Long): Long = deadlineNanos - System.nanoTime()

    private def remainingMillis(deadlineNanos: Long): Long = {
        val nanos = remainingNanos(deadlineNanos)
        if (nanos <= 0L) {
            0L
        } else {
            Math.max(1L, TimeUnit.NANOSECONDS.toMillis(nanos))
        }
    }

    private def remainingDuration(deadlineNanos: Long): Duration = {
        val nanos = remainingNanos(deadlineNanos)
        if (nanos <= 0L) {
            Duration.ZERO
        } else {
            Duration.ofNanos(nanos)
        }
    }

    private def isInterrupt(error: Throwable): Boolean = {
        var current = error
        while (current != null) {
            if (current.isInstanceOf[InterruptedException] || current.isInstanceOf[InterruptException]) {
                return true
            }
            current = current.getCause
        }
        false
    }

    private def sanitizeError(error: Throwable): String = {
        val cause = error match {
            case ex: ExecutionException if ex.getCause != null => ex.getCause
            case ex: CompletionException if ex.getCause != null => ex.getCause
            case other => other
        }
        cause match {
            case _: JavaTimeoutException | _: KafkaTimeoutException => "Kafka 请求超时"
            case _: InterruptedException | _: InterruptException => "查询已中断"
            case _: UnknownTopicOrPartitionException => "Topic 或分区不存在"
            case _: LeaderNotAvailableException | _: NotLeaderOrFollowerException => "分区 Leader 不可用"
            case other => KafkaAdminResults.reason(other)
        }
    }

    def send(topic: String, partition: Int, key: String, value: String, num: Int): Unit = {
        send(topic, partition, key, value, num, Array.empty, Array.empty, sync = false)
    }

    def send(topic: String,
             partition: Int,
             key: String,
             value: String,
             num: Int,
             headerKeys: Array[String],
             headerValues: Array[String],
             sync: Boolean): (Boolean, String) = {
        withProducerAndCatchError(producer => {
            val target: Integer = if (partition == -1) null else Integer.valueOf(partition)
            val headers = headerKeys.zip(headerValues).map { case (name, text) =>
                new RecordHeader(name, Option(text).map(_.getBytes(StandardCharsets.UTF_8)).orNull)
            }
            val results = ArrayBuffer.empty[Future[RecordMetadata]]
            for (a <- 1 to num) {
                val record = new ProducerRecord[String, String](topic, target, key, value)
                headers.foreach(record.headers().add)
                results += producer.send(record)
            }
            if (sync) {
                results.foreach(_.get())
            }
            (true, "")
        }, e => {
              log.error("send failed: {}", e.getClass.getSimpleName)
              (false, "消息发送失败，请检查集群连接、权限及分区配置")
        })

    }.asInstanceOf[(Boolean, String)]

    def sendSync(record: ProducerRecord[Array[Byte], Array[Byte]]): (Boolean, String) = {
        withByteProducerAndCatchError(producer => {
            val metadata = producer.send(record).get()
            (true, metadata.toString())
        }, e => {
            log.error("sendSync failed: {}", e.getClass.getSimpleName)
            (false, "消息发送失败，请检查集群连接、权限及分区配置")
        }).asInstanceOf[(Boolean, String)]
    }

    def delete(recordsToDelete: util.Map[TopicPartition, RecordsToDelete]): (Boolean, String) = {
      withAdminClientAndCatchError(admin => {
        admin.deleteRecords(recordsToDelete, withTimeoutMs(new DeleteRecordsOptions())).all().get()
        (true, "")
      }, e => {
        log.error("delete message error.", e)
        (false, "delete error :" + e.getMessage)
      }).asInstanceOf[(Boolean, String)]
    }
}
