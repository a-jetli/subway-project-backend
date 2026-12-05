package io.github.ajetli.subway.api;

import io.github.ajetli.subway.schedule.Schedule;
import io.github.ajetli.subway.schedule.ScheduleParser;
import io.github.ajetli.subway.schedule.StationGroups;
import io.github.ajetli.subway.schedule.TestScheduleZip;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

class TestPennStationSchedule {

    /**
     * Three complexes: 164 (A28, A train) and 318 (128, 1 train) are grouped as 164+318.
     * Complex 611 (127 and A27) is the other end. The 1 train from 318 is faster than the A train from 164.
     * A28 is placed ~1 km north-west of 128 so the walking test can stand next to 318 while over 800 m from 164.
     */
    static Schedule create(Path tempFolder) throws Exception {
        Map<String, String> files = TestScheduleZip.validFiles();
        files.put("stops.txt", """
                stop_id,stop_name,stop_lat,stop_lon,location_type,parent_station
                A28,34 St-Penn Station,40.7580,-74.0000,1,
                A28N,34 St-Penn Station,40.7580,-74.0000,,A28
                A28S,34 St-Penn Station,40.7580,-74.0000,,A28
                128,34 St-Penn Station,40.7504,-73.9911,1,
                128N,34 St-Penn Station,40.7504,-73.9911,,128
                128S,34 St-Penn Station,40.7504,-73.9911,,128
                A27,42 St-Port Authority,40.7700,-73.9900,1,
                A27N,42 St-Port Authority,40.7700,-73.9900,,A27
                A27S,42 St-Port Authority,40.7700,-73.9900,,A27
                127,Times Sq-42 St,40.7700,-73.9875,1,
                127N,Times Sq-42 St,40.7700,-73.9875,,127
                127S,Times Sq-42 St,40.7700,-73.9875,,127
                """);
        files.put("routes.txt", """
                route_id,route_short_name,route_long_name,route_color,route_text_color
                1,1,Broadway - 7 Avenue Local,D82233,FFFFFF
                A,A,8 Avenue Express,0039A6,FFFFFF
                """);
        files.put("trips.txt", """
                route_id,trip_id,service_id,trip_headsign,direction_id,shape_id
                A,SLOW_A_NORTH,Weekday,Inwood,0,
                1,FAST_1_NORTH,Weekday,Van Cortlandt,0,
                A,SLOW_A_SOUTH,Weekday,Far Rockaway,1,
                1,FAST_1_SOUTH,Weekday,South Ferry,1,
                """);
        files.put("stop_times.txt", """
                trip_id,stop_id,arrival_time,departure_time,stop_sequence
                SLOW_A_NORTH,A28N,08:05:00,08:05:00,1
                SLOW_A_NORTH,A27N,08:25:00,08:25:00,2
                FAST_1_NORTH,128N,08:05:00,08:05:00,1
                FAST_1_NORTH,127N,08:12:00,08:12:00,2
                SLOW_A_SOUTH,A27S,08:05:00,08:05:00,1
                SLOW_A_SOUTH,A28S,08:30:00,08:30:00,2
                FAST_1_SOUTH,127S,08:05:00,08:05:00,1
                FAST_1_SOUTH,128S,08:18:00,08:18:00,2
                """);
        files.put("transfers.txt", "from_stop_id,to_stop_id,transfer_type,min_transfer_time\n");
        files.put("shapes.txt", "shape_id,shape_pt_sequence,shape_pt_lat,shape_pt_lon\n");
        Path zip = TestScheduleZip.write(tempFolder.resolve("penn.zip"), files);
        Path stations = Files.writeString(tempFolder.resolve("penn-stations.csv"), """
                GTFS Stop ID,Complex ID,North Direction Label,South Direction Label
                A28,164,Uptown,Downtown
                128,318,Uptown,Downtown
                A27,611,Uptown,Downtown
                127,611,Uptown,Downtown
                """);
        return ScheduleParser.parse(zip, stations, StationGroups.parse("164 318"));
    }
}
