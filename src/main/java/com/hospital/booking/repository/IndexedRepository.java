package com.hospital.booking.repository;

import com.hospital.booking.model.OperationResult;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.NavigableSet;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.concurrent.locks.ReentrantReadWriteLock;
import java.util.function.Function;
import java.util.function.Predicate;

/**
 * Thread-safe, generic repository backed by:
 * <ul>
 *   <li>Primary lookup {@link Map} ({@link HashMap}) for O(1) ID access</li>
 *   <li>Secondary index {@link Map}s mapping {@code indexName -> (key -> Set&lt;ID&gt;)}</li>
 *   <li>Distinct value {@link Set}s per registered index (e.g., departments, statuses)</li>
 *   <li>Sorted {@link NavigableSet} ({@link TreeSet}) for O(log N) range queries</li>
 *   <li>Copy-on-dirty unmodifiable {@link List} snapshot for O(1) repeated sorted reads</li>
 * </ul>
 *
 * @param <ID> primary key type (must be {@link Comparable})
 * @param <T>  entity type (must be {@link Comparable})
 */
public final class IndexedRepository<ID extends Comparable<? super ID>, T extends Comparable<? super T>> {

    private final Class<ID> idType;
    private final Class<T> entityType;
    private final Function<T, ID> idExtractor;
    private final Comparator<T> primaryComparator;

    private final Map<ID, T> primaryMap = new HashMap<>();
    private final Map<String, Function<T, ?>> indexExtractors = new LinkedHashMap<>();
    private final Map<String, Map<Object, Set<ID>>> secondaryIndexes = new HashMap<>();
    private final Map<String, Set<Object>> distinctValueSets = new HashMap<>();
    private final NavigableSet<T> sortedSet;

    private final Map<String, SortedView<ID, T>> sortedViews = new LinkedHashMap<>();

    private List<T> sortedSnapshotCache = Collections.emptyList();
    private boolean snapshotDirty = false;

    private final ReentrantReadWriteLock lock = new ReentrantReadWriteLock();

    public IndexedRepository(
            Class<ID> idType,
            Class<T> entityType,
            Function<T, ID> idExtractor
    ) {
        this(idType, entityType, idExtractor, Comparator.naturalOrder());
    }

    public IndexedRepository(
            Class<ID> idType,
            Class<T> entityType,
            Function<T, ID> idExtractor,
            Comparator<? super T> comparator
    ) {
        this.idType = Objects.requireNonNull(idType, "idType must not be null");
        this.entityType = Objects.requireNonNull(entityType, "entityType must not be null");
        this.idExtractor = Objects.requireNonNull(idExtractor, "idExtractor must not be null");
        Comparator<? super T> baseComparator = Objects.requireNonNull(comparator, "comparator must not be null");

        // Tie-break on primary ID so TreeSet never collapses distinct entities whose sort keys match.
        this.primaryComparator = (left, right) -> {
            int cmp = baseComparator.compare(left, right);
            if (cmp != 0) {
                return cmp;
            }
            return idExtractor.apply(left).compareTo(idExtractor.apply(right));
        };
        this.sortedSet = new TreeSet<>(this.primaryComparator);
    }

    /**
     * Registers a named secondary index and backfills any already-stored entities.
     */
    public OperationResult<Void> registerIndex(String indexName, Function<T, ?> extractor) {
        if (indexName == null || indexName.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INDEX", "indexName", "Index name must not be null or blank");
        }
        if (extractor == null) {
            return OperationResult.fail("ERR_INVALID_INDEX", "extractor", "Index extractor must not be null");
        }

        String normalized = indexName.trim();
        lock.writeLock().lock();
        try {
            if (indexExtractors.containsKey(normalized)) {
                return OperationResult.fail("ERR_DUPLICATE_INDEX", "indexName", "Index already registered: " + normalized);
            }
            indexExtractors.put(normalized, extractor);
            Map<Object, Set<ID>> bucketMap = new HashMap<>();
            Set<Object> distinctSet = new LinkedHashSet<>();
            secondaryIndexes.put(normalized, bucketMap);
            distinctValueSets.put(normalized, distinctSet);

            for (Map.Entry<ID, T> entry : primaryMap.entrySet()) {
                Object key = normalizeKey(extractor.apply(entry.getValue()));
                if (key != null) {
                    bucketMap.computeIfAbsent(key, ignored -> new LinkedHashSet<>()).add(entry.getKey());
                    distinctSet.add(key);
                }
            }
            return OperationResult.ok(null);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Registers a named filtered and sorted live view backed by a NavigableSet and cached unmodifiable List.
     */
    public OperationResult<Void> registerSortedView(
            String viewName,
            Predicate<? super T> filter,
            Comparator<? super T> comparator
    ) {
        if (viewName == null || viewName.isBlank()) {
            return OperationResult.fail("ERR_INVALID_VIEW", "viewName", "View name must not be null or blank");
        }
        if (filter == null) {
            return OperationResult.fail("ERR_INVALID_VIEW", "filter", "View filter predicate must not be null");
        }
        if (comparator == null) {
            return OperationResult.fail("ERR_INVALID_VIEW", "comparator", "View comparator must not be null");
        }

        String normalized = viewName.trim();
        lock.writeLock().lock();
        try {
            if (sortedViews.containsKey(normalized)) {
                return OperationResult.fail("ERR_DUPLICATE_VIEW", "viewName", "Sorted view already registered: " + normalized);
            }
            SortedView<ID, T> view = new SortedView<>(filter, comparator, idExtractor);
            for (T entity : primaryMap.values()) {
                view.onUpsert(null, entity);
            }
            sortedViews.put(normalized, view);
            return OperationResult.ok(null);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Upserts a typed entity into primary map, all secondary indexes, distinct sets, and sorted NavigableSet.
     */
    public OperationResult<T> save(T entity) {
        if (entity == null) {
            return OperationResult.fail("ERR_NULL_ENTITY", "entity", "Entity must not be null");
        }
        if (!entityType.isInstance(entity)) {
            return OperationResult.fail(
                    "ERR_TYPE_MISMATCH",
                    "entity",
                    "Expected entity of type " + entityType.getSimpleName() + " but got " + entity.getClass().getSimpleName()
            );
        }

        ID id;
        try {
            id = idExtractor.apply(entity);
        } catch (RuntimeException ex) {
            return OperationResult.fail("ERR_ID_EXTRACTION", "id", "Failed to extract entity ID: " + ex.getMessage());
        }

        if (id == null) {
            return OperationResult.fail("ERR_NULL_ID", "id", "Extracted entity ID must not be null");
        }
        if (id instanceof String str && str.isBlank()) {
            return OperationResult.fail("ERR_BLANK_ID", "id", "Entity ID must not be blank");
        }

        lock.writeLock().lock();
        try {
            saveInternal(id, entity);
            return OperationResult.ok(entity);
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Non-crashing untyped save guard for raw/external payloads where callers might pass wrong-type objects.
     */
    public OperationResult<T> saveUntyped(Object rawEntity) {
        if (rawEntity == null) {
            return OperationResult.fail("ERR_NULL_ENTITY", "entity", "Entity must not be null");
        }
        if (!entityType.isInstance(rawEntity)) {
            return OperationResult.fail(
                    "ERR_TYPE_MISMATCH",
                    "entity",
                    "Expected " + entityType.getName() + " but received " + rawEntity.getClass().getName()
            );
        }
        return save(entityType.cast(rawEntity));
    }

    /**
     * Bulk saves a collection of entities, validating upfront and recording per-item failures without crashing.
     */
    public BatchSaveResult<T> saveAll(Collection<T> entities) {
        if (entities == null) {
            return new BatchSaveResult<>(
                    0,
                    0,
                    List.of(OperationResult.fail("ERR_NULL_COLLECTION", "entities", "Entity collection must not be null"))
            );
        }
        if (entities.isEmpty()) {
            return new BatchSaveResult<>(0, 0, List.of());
        }

        int savedCount = 0;
        List<OperationResult<T>> failures = new ArrayList<>();

        lock.writeLock().lock();
        try {
            for (T candidate : entities) {
                if (candidate == null) {
                    failures.add(OperationResult.fail("ERR_NULL_ENTITY", "entity", "Skipped null element in batch"));
                    continue;
                }
                if (!entityType.isInstance(candidate)) {
                    failures.add(OperationResult.fail(
                            "ERR_TYPE_MISMATCH",
                            "entity",
                            "Expected " + entityType.getSimpleName() + " but got " + candidate.getClass().getSimpleName()
                    ));
                    continue;
                }
                ID id = idExtractor.apply(candidate);
                if (id == null || (id instanceof String s && s.isBlank())) {
                    failures.add(OperationResult.fail("ERR_INVALID_ID", "id", "Entity ID must not be null or blank"));
                    continue;
                }
                saveInternal(id, candidate);
                savedCount++;
            }
        } finally {
            lock.writeLock().unlock();
        }

        return new BatchSaveResult<>(savedCount, failures.size(), Collections.unmodifiableList(failures));
    }

    private void saveInternal(ID id, T entity) {
        T existing = primaryMap.get(id);
        if (existing != null) {
            removeFromSecondaryIndexes(id, existing);
            sortedSet.remove(existing);
        }
        primaryMap.put(id, entity);
        addToSecondaryIndexes(id, entity);
        sortedSet.add(entity);
        for (SortedView<ID, T> view : sortedViews.values()) {
            view.onUpsert(existing, entity);
        }
        snapshotDirty = true;
    }

    public OperationResult<T> findById(ID id) {
        if (id == null) {
            return OperationResult.fail("ERR_NULL_ID", "id", "Lookup ID must not be null");
        }
        if (id instanceof String str && str.isBlank()) {
            return OperationResult.fail("ERR_BLANK_ID", "id", "Lookup ID must not be blank");
        }

        lock.readLock().lock();
        try {
            T found = primaryMap.get(id);
            if (found == null) {
                return OperationResult.fail("ERR_NOT_FOUND", "id", "No entity found for ID: " + id);
            }
            return OperationResult.ok(found);
        } finally {
            lock.readLock().unlock();
        }
    }

    public OperationResult<T> findByIdUntyped(Object rawId) {
        if (rawId == null) {
            return OperationResult.fail("ERR_NULL_ID", "id", "Lookup ID must not be null");
        }
        if (!idType.isInstance(rawId)) {
            return OperationResult.fail(
                    "ERR_TYPE_MISMATCH",
                    "id",
                    "Expected ID of type " + idType.getSimpleName() + " but received " + rawId.getClass().getSimpleName()
            );
        }
        return findById(idType.cast(rawId));
    }

    public Optional<T> findOptionalById(ID id) {
        if (id == null || (id instanceof String s && s.isBlank())) {
            return Optional.empty();
        }
        lock.readLock().lock();
        try {
            return Optional.ofNullable(primaryMap.get(id));
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Queries entities matching a secondary index key in O(1 + k) where k is the matching bucket size.
     */
    public OperationResult<List<T>> findByIndex(String indexName, Object key) {
        if (indexName == null || indexName.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INDEX", "indexName", "Index name must not be null or blank");
        }
        Object normalizedKey = normalizeKey(key);
        if (normalizedKey == null) {
            return OperationResult.fail("ERR_INVALID_KEY", "key", "Index lookup key must not be null or blank");
        }

        String normalizedIndex = indexName.trim();
        lock.readLock().lock();
        try {
            Map<Object, Set<ID>> bucketMap = secondaryIndexes.get(normalizedIndex);
            if (bucketMap == null) {
                return OperationResult.fail("ERR_UNKNOWN_INDEX", "indexName", "No index registered with name: " + normalizedIndex);
            }
            Set<ID> ids = bucketMap.get(normalizedKey);
            if (ids == null || ids.isEmpty()) {
                return OperationResult.ok(Collections.emptyList());
            }
            List<T> result = new ArrayList<>(ids.size());
            for (ID id : ids) {
                T entity = primaryMap.get(id);
                if (entity != null) {
                    result.add(entity);
                }
            }
            return OperationResult.ok(Collections.unmodifiableList(result));
        } finally {
            lock.readLock().unlock();
        }
    }

    public OperationResult<List<T>> findByIndexSorted(
            String indexName,
            Object key,
            Comparator<? super T> comparator
    ) {
        if (comparator == null) {
            return OperationResult.fail("ERR_NULL_COMPARATOR", "comparator", "Comparator must not be null");
        }
        OperationResult<List<T>> raw = findByIndex(indexName, key);
        if (raw.isFailure()) {
            return raw;
        }
        List<T> mutable = new ArrayList<>(raw.orElse(Collections.emptyList()));
        mutable.sort(comparator);
        return OperationResult.ok(Collections.unmodifiableList(mutable));
    }

    /**
     * Returns an unmodifiable Set of distinct active values tracked for the given secondary index.
     */
    public OperationResult<Set<Object>> getDistinctIndexValues(String indexName) {
        if (indexName == null || indexName.isBlank()) {
            return OperationResult.fail("ERR_INVALID_INDEX", "indexName", "Index name must not be null or blank");
        }
        String normalizedIndex = indexName.trim();
        lock.readLock().lock();
        try {
            Set<Object> distinct = distinctValueSets.get(normalizedIndex);
            if (distinct == null) {
                return OperationResult.fail("ERR_UNKNOWN_INDEX", "indexName", "No index registered with name: " + normalizedIndex);
            }
            return OperationResult.ok(Collections.unmodifiableSet(new LinkedHashSet<>(distinct)));
        } finally {
            lock.readLock().unlock();
        }
    }

    public <K> OperationResult<Set<K>> getDistinctIndexValues(String indexName, Class<K> valueType) {
        if (valueType == null) {
            return OperationResult.fail("ERR_NULL_TYPE", "valueType", "Value type must not be null");
        }
        OperationResult<Set<Object>> raw = getDistinctIndexValues(indexName);
        if (raw.isFailure()) {
            return OperationResult.fail(raw.getErrorCode(), raw.getField(), raw.getErrorMessage());
        }
        Set<K> typed = new LinkedHashSet<>();
        for (Object value : raw.orElse(Collections.emptySet())) {
            if (!valueType.isInstance(value)) {
                return OperationResult.fail(
                        "ERR_TYPE_MISMATCH",
                        "valueType",
                        "Index '" + indexName + "' contains value of type " + value.getClass().getSimpleName()
                                + " instead of " + valueType.getSimpleName()
                );
            }
            typed.add(valueType.cast(value));
        }
        return OperationResult.ok(Collections.unmodifiableSet(typed));
    }

    /**
     * Performs an O(log N + k) ordered range query backed directly by TreeSet.subSet.
     */
    public OperationResult<List<T>> findRange(T fromInclusive, T toExclusive) {
        if (fromInclusive == null || toExclusive == null) {
            return OperationResult.fail("ERR_INVALID_RANGE", "range", "Range bounds must not be null");
        }
        if (primaryComparator.compare(fromInclusive, toExclusive) > 0) {
            return OperationResult.fail("ERR_INVALID_RANGE", "range", "Lower bound must not exceed upper bound");
        }

        lock.readLock().lock();
        try {
            NavigableSet<T> view = sortedSet.subSet(fromInclusive, true, toExclusive, false);
            return OperationResult.ok(List.copyOf(view));
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Returns an unmodifiable sorted List snapshot, cached and rebuilt only when the repository mutates.
     */
    public List<T> getSortedSnapshot() {
        lock.readLock().lock();
        if (!snapshotDirty) {
            try {
                return sortedSnapshotCache;
            } finally {
                lock.readLock().unlock();
            }
        }
        lock.readLock().unlock();

        lock.writeLock().lock();
        try {
            if (snapshotDirty) {
                sortedSnapshotCache = List.copyOf(sortedSet);
                snapshotDirty = false;
            }
            return sortedSnapshotCache;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public OperationResult<List<T>> getSortedSnapshot(Comparator<? super T> customComparator) {
        if (customComparator == null) {
            return OperationResult.fail("ERR_NULL_COMPARATOR", "comparator", "Comparator must not be null");
        }
        List<T> copy = new ArrayList<>(getSortedSnapshot());
        copy.sort(customComparator);
        return OperationResult.ok(Collections.unmodifiableList(copy));
    }

    public OperationResult<List<T>> getPage(int pageIndex, int pageSize) {
        if (pageIndex < 0) {
            return OperationResult.fail("ERR_INVALID_PAGE", "pageIndex", "Page index must be >= 0");
        }
        if (pageSize <= 0) {
            return OperationResult.fail("ERR_INVALID_PAGE_SIZE", "pageSize", "Page size must be > 0");
        }

        List<T> snapshot = getSortedSnapshot();
        int from = pageIndex * pageSize;
        if (from >= snapshot.size()) {
            return OperationResult.ok(Collections.emptyList());
        }
        int to = Math.min(snapshot.size(), from + pageSize);
        return OperationResult.ok(snapshot.subList(from, to));
    }

    public NavigableSet<T> getNavigableSetCopy() {
        lock.readLock().lock();
        try {
            TreeSet<T> copy = new TreeSet<>(primaryComparator);
            copy.addAll(sortedSet);
            return Collections.unmodifiableNavigableSet(copy);
        } finally {
            lock.readLock().unlock();
        }
    }

    /**
     * Returns the cached unmodifiable sorted List for a registered live view.
     */
    public OperationResult<List<T>> getSortedView(String viewName) {
        if (viewName == null || viewName.isBlank()) {
            return OperationResult.fail("ERR_INVALID_VIEW", "viewName", "View name must not be null or blank");
        }
        String normalized = viewName.trim();

        lock.readLock().lock();
        SortedView<ID, T> view = sortedViews.get(normalized);
        if (view == null) {
            lock.readLock().unlock();
            return OperationResult.fail("ERR_UNKNOWN_VIEW", "viewName", "No sorted view registered with name: " + normalized);
        }
        if (!view.dirty) {
            try {
                return OperationResult.ok(view.snapshotCache);
            } finally {
                lock.readLock().unlock();
            }
        }
        lock.readLock().unlock();

        lock.writeLock().lock();
        try {
            SortedView<ID, T> writeView = sortedViews.get(normalized);
            if (writeView == null) {
                return OperationResult.fail("ERR_UNKNOWN_VIEW", "viewName", "No sorted view registered with name: " + normalized);
            }
            return OperationResult.ok(writeView.getSnapshot());
        } finally {
            lock.writeLock().unlock();
        }
    }

    /**
     * Returns at most {@code limit} leading elements from a registered sorted view in O(limit) under read lock,
     * avoiding full-view snapshot materialization during concurrent writes.
     */
    public OperationResult<List<T>> getSortedViewHead(String viewName, int limit) {
        if (viewName == null || viewName.isBlank()) {
            return OperationResult.fail("ERR_INVALID_VIEW", "viewName", "View name must not be null or blank");
        }
        if (limit <= 0) {
            return OperationResult.fail("ERR_INVALID_LIMIT", "limit", "Limit must be > 0");
        }
        String normalized = viewName.trim();
        lock.readLock().lock();
        try {
            SortedView<ID, T> view = sortedViews.get(normalized);
            if (view == null) {
                return OperationResult.fail("ERR_UNKNOWN_VIEW", "viewName", "No sorted view registered with name: " + normalized);
            }
            return OperationResult.ok(view.head(limit));
        } finally {
            lock.readLock().unlock();
        }
    }

    public int getSortedViewSize(String viewName) {
        if (viewName == null || viewName.isBlank()) {
            return 0;
        }
        lock.readLock().lock();
        try {
            SortedView<ID, T> view = sortedViews.get(viewName.trim());
            return view == null ? 0 : view.tree.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    public OperationResult<T> deleteById(ID id) {
        if (id == null || (id instanceof String s && s.isBlank())) {
            return OperationResult.fail("ERR_INVALID_ID", "id", "Delete ID must not be null or blank");
        }

        lock.writeLock().lock();
        try {
            T removed = primaryMap.remove(id);
            if (removed == null) {
                return OperationResult.fail("ERR_NOT_FOUND", "id", "No entity found to delete for ID: " + id);
            }
            removeFromSecondaryIndexes(id, removed);
            sortedSet.remove(removed);
            for (SortedView<ID, T> view : sortedViews.values()) {
                view.onDelete(removed);
            }
            snapshotDirty = true;
            return OperationResult.ok(removed);
        } finally {
            lock.writeLock().unlock();
        }
    }

    public int size() {
        lock.readLock().lock();
        try {
            return primaryMap.size();
        } finally {
            lock.readLock().unlock();
        }
    }

    public boolean isEmpty() {
        return size() == 0;
    }

    public void clear() {
        lock.writeLock().lock();
        try {
            primaryMap.clear();
            for (Map<Object, Set<ID>> bucketMap : secondaryIndexes.values()) {
                bucketMap.clear();
            }
            for (Set<Object> distinctSet : distinctValueSets.values()) {
                distinctSet.clear();
            }
            sortedSet.clear();
            for (SortedView<ID, T> view : sortedViews.values()) {
                view.clear();
            }
            sortedSnapshotCache = Collections.emptyList();
            snapshotDirty = false;
        } finally {
            lock.writeLock().unlock();
        }
    }

    public RepositoryMetrics getMetrics() {
        lock.readLock().lock();
        try {
            Map<String, Integer> distinctCounts = new LinkedHashMap<>();
            for (Map.Entry<String, Set<Object>> entry : distinctValueSets.entrySet()) {
                distinctCounts.put(entry.getKey(), entry.getValue().size());
            }
            return new RepositoryMetrics(
                    primaryMap.size(),
                    indexExtractors.size(),
                    sortedSet.size(),
                    !snapshotDirty,
                    Collections.unmodifiableMap(distinctCounts)
            );
        } finally {
            lock.readLock().unlock();
        }
    }

    private void addToSecondaryIndexes(ID id, T entity) {
        for (Map.Entry<String, Function<T, ?>> entry : indexExtractors.entrySet()) {
            String indexName = entry.getKey();
            Object key = normalizeKey(entry.getValue().apply(entity));
            if (key != null) {
                secondaryIndexes.get(indexName)
                        .computeIfAbsent(key, ignored -> new LinkedHashSet<>())
                        .add(id);
                distinctValueSets.get(indexName).add(key);
            }
        }
    }

    private void removeFromSecondaryIndexes(ID id, T entity) {
        for (Map.Entry<String, Function<T, ?>> entry : indexExtractors.entrySet()) {
            String indexName = entry.getKey();
            Object key = normalizeKey(entry.getValue().apply(entity));
            if (key != null) {
                Map<Object, Set<ID>> bucketMap = secondaryIndexes.get(indexName);
                Set<ID> ids = bucketMap.get(key);
                if (ids != null) {
                    ids.remove(id);
                    if (ids.isEmpty()) {
                        bucketMap.remove(key);
                        distinctValueSets.get(indexName).remove(key);
                    }
                }
            }
        }
    }

    private static Object normalizeKey(Object rawKey) {
        if (rawKey == null) {
            return null;
        }
        if (rawKey instanceof String s) {
            String trimmed = s.trim();
            return trimmed.isEmpty() ? null : trimmed;
        }
        return rawKey;
    }

    public record BatchSaveResult<T>(
            int savedCount,
            int failedCount,
            List<OperationResult<T>> failures
    ) {
    }

    public record RepositoryMetrics(
            int totalRecords,
            int registeredIndexes,
            int navigableSetSize,
            boolean snapshotCacheWarm,
            Map<String, Integer> distinctKeyCountsByIndex
    ) {
    }

    private static final class SortedView<ID extends Comparable<? super ID>, T> {
        private final Predicate<? super T> filter;
        private final NavigableSet<T> tree;
        private List<T> snapshotCache = Collections.emptyList();
        private boolean dirty = false;

        private SortedView(
                Predicate<? super T> filter,
                Comparator<? super T> baseComparator,
                Function<T, ID> idExtractor
        ) {
            this.filter = filter;
            Comparator<T> tieBroken = (left, right) -> {
                int cmp = baseComparator.compare(left, right);
                if (cmp != 0) {
                    return cmp;
                }
                return idExtractor.apply(left).compareTo(idExtractor.apply(right));
            };
            this.tree = new TreeSet<>(tieBroken);
        }

        private void onUpsert(T previous, T next) {
            if (previous != null && tree.remove(previous)) {
                dirty = true;
            }
            if (filter.test(next)) {
                tree.add(next);
                dirty = true;
            }
        }

        private void onDelete(T removed) {
            if (removed != null && tree.remove(removed)) {
                dirty = true;
            }
        }

        private void clear() {
            tree.clear();
            snapshotCache = Collections.emptyList();
            dirty = false;
        }

        private List<T> getSnapshot() {
            if (dirty) {
                snapshotCache = List.copyOf(tree);
                dirty = false;
            }
            return snapshotCache;
        }

        private List<T> head(int limit) {
            if (!dirty) {
                return snapshotCache.size() <= limit ? snapshotCache : snapshotCache.subList(0, limit);
            }
            List<T> result = new ArrayList<>(Math.min(limit, tree.size()));
            for (T item : tree) {
                if (result.size() >= limit) {
                    break;
                }
                result.add(item);
            }
            return Collections.unmodifiableList(result);
        }
    }
}
