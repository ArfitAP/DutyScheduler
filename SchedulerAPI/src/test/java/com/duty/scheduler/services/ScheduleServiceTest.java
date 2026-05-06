package com.duty.scheduler.services;

import com.duty.scheduler.DTO.ActiveUsersDTO;
import com.duty.scheduler.models.Room;
import com.duty.scheduler.models.User;
import com.duty.scheduler.models.UserActive;
import com.duty.scheduler.repository.UserActiveRepository;
import com.duty.scheduler.repository.UserRepository;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.bean.override.mockito.MockitoBean;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;

import static org.junit.jupiter.api.Assertions.*;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.*;

@SpringBootTest
class ScheduleServiceTest {

    @Autowired
    ScheduleService scheduleService;

    @MockitoBean
    UserActiveRepository userActiveRepository;

    @MockitoBean
    UserRepository userRepository;

    @Test
    void updateUserActivesInJanuary2024() {

        // Arrange
        LocalDate localDate = LocalDate.of(2024, 1, 1);
        Integer userId = 1;
        List<ActiveUsersDTO> userActives = new ArrayList<>();
        userActives.add(new ActiveUsersDTO(1L, "Test", localDate, true));
        userActives.add(new ActiveUsersDTO(2L, "Test", localDate, true));

        // Mocking behavior of userRepository
        User user = new User(); // Assuming you have a User class
        when(userRepository.getReferenceById(anyLong())).thenReturn(user);

        // Mocking behavior of userActiveRepository
        when(userActiveRepository.findByRoomAndMonth(any(Room.class), any(LocalDate.class))).thenReturn(new ArrayList<>());

        // Act
        boolean result = scheduleService.updateUserActivesInMonth(1L, localDate, userId, userActives);

        // Assert
        assertTrue(result);
        verify(userActiveRepository, times(1)).deleteAll(anyList());
        verify(userActiveRepository, times(2)).save(any(UserActive.class));
        verify(userActiveRepository, times(1)).flush();

    }
}